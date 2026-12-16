import { spawn } from "node:child_process";
import { chmodSync, existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import { DATA_DIR, isValidSshUserHost, isValidVpsSshTarget, vpsSshAlias, vpsSshPort, type AppConfig } from "./config.ts";
import { augmentedPath } from "./env-path.ts";
import { killCliTree } from "./procs.ts";
import { vpsIdentityArgsFor, vpsSshLaunch } from "./vps-computer.ts";
import { prepareVpsSsh, VPS_SSH_DIR } from "./vps-ssh.ts";

export interface VpsPublicKeyInfo {
  name: string;
  key: string;
  source: "app" | "user";
}

export interface VpsSshSetupInfo {
  sshAlias: string;
  configured: boolean;
  hasPrivateKey: boolean;
  publicKeys: VpsPublicKeyInfo[];
}

export interface VpsSshTestResult {
  target: string;
  sshReachable: boolean;
  authOk: boolean;
  dockerAvailable: boolean;
  dockerVersion: string | null;
  error: string | null;
  hint: string | null;
}

const KEY_NAMES = ["id_ed25519", "id_ecdsa", "id_rsa", "id_dsa"] as const;

function readPublicKeysFrom(dir: string, source: "app" | "user"): VpsPublicKeyInfo[] {
  const keys: VpsPublicKeyInfo[] = [];
  for (const base of KEY_NAMES) {
    const pubPath = join(dir, `${base}.pub`);
    if (!existsSync(pubPath)) continue;
    try {
      const content = readFileSync(pubPath, "utf8").trim();
      if (content) keys.push({ name: `${base}.pub`, key: content, source });
    } catch {
      // Unreadable key file; skip.
    }
  }
  return keys;
}

export function getVpsSshSetup(cfg: AppConfig): VpsSshSetupInfo {
  const sshDir = join(DATA_DIR, VPS_SSH_DIR);
  const userSshDir = join(homedir(), ".ssh");
  const appKeys = readPublicKeysFrom(sshDir, "app");
  const seen = new Set(appKeys.map((item) => item.key));
  const userKeys = process.platform === "android"
    ? []
    : readPublicKeysFrom(userSshDir, "user").filter((item) => !seen.has(item.key));
  const hasAppPrivateKey = KEY_NAMES.some((name) => existsSync(join(sshDir, name)));
  const hasUserPrivateKey = process.platform !== "android" && KEY_NAMES.some((name) => existsSync(join(userSshDir, name)));
  const alias = vpsSshAlias(cfg) ?? "";
  return {
    sshAlias: alias,
    configured: Boolean(alias),
    hasPrivateKey: hasAppPrivateKey || hasUserPrivateKey,
    publicKeys: [...appKeys, ...userKeys],
  };
}

function runCommand(command: string, args: string[], env: NodeJS.ProcessEnv, timeoutMs = 15_000): Promise<{ code: number | null; stdout: string; stderr: string }> {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, { env, stdio: ["ignore", "pipe", "pipe"], windowsHide: true });
    let stdout = "";
    let stderr = "";
    let settled = false;
    const finish = (fn: () => void) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      fn();
    };
    const timer = setTimeout(() => {
      void killCliTree(child, 2_000).then(() => finish(() => reject(new Error("SSH command timed out"))));
    }, timeoutMs);
    timer.unref?.();
    child.stdout?.setEncoding("utf8");
    child.stderr?.setEncoding("utf8");
    child.stdout?.on("data", (chunk: string) => { stdout += chunk; });
    child.stderr?.on("data", (chunk: string) => { stderr += chunk; });
    child.on("error", (err) => finish(() => reject(err)));
    child.on("close", (code) => finish(() => resolve({ code, stdout, stderr })));
  });
}

function shellQuote(value: string): string {
  return `'${value.replace(/'/g, "'\\''")}'`;
}

export async function generateVpsSshKey(overwrite = false): Promise<{ publicKey: string; name: string }> {
  const sshDir = join(DATA_DIR, VPS_SSH_DIR);
  mkdirSync(sshDir, { recursive: true, mode: 0o700 });
  const keyPath = join(sshDir, "id_ed25519");
  const pubPath = `${keyPath}.pub`;
  if (!overwrite && existsSync(keyPath) && existsSync(pubPath)) {
    return { publicKey: readFileSync(pubPath, "utf8").trim(), name: "id_ed25519.pub" };
  }

  if (process.platform === "android") {
    const launch = await vpsSshLaunch(["-V"]);
    const linuxDir = process.env.OMB_ANDROID_LINUX_DIR;
    const rootfs = process.env.OMB_ANDROID_ROOTFS;
    if (!linuxDir || !rootfs) throw Object.assign(new Error("Android Linux environment is not configured"), { status: 409 });
    const prootArgs = [
      "-R", rootfs,
      "-0",
      "-b", `${rootfs}/etc/passwd:/etc/passwd`,
      "-b", `${rootfs}/etc/group:/etc/group`,
      "-b", `${rootfs}/etc/shadow:/etc/shadow`,
      "-b", `${sshDir}:/${sshDir.replace(/^\//, "")}`,
      "-b", `${join(linuxDir, "tmp")}:/tmp`,
      "-w", "/root", "/bin/bash", "-lc",
      `rm -f ${shellQuote(keyPath)} ${shellQuote(pubPath)} && ssh-keygen -t ed25519 -N "" -C "openmausbot" -f ${shellQuote(keyPath)}`,
    ];
    const result = await runCommand(launch.command, prootArgs, launch.env, 20_000);
    if (result.code !== 0) {
      throw new Error(result.stderr.trim() || "Failed to generate SSH key");
    }
  } else {
    const args = ["-t", "ed25519", "-N", "", "-C", "openmausbot", "-f", keyPath];
    if (overwrite && existsSync(keyPath)) {
      const { unlinkSync } = await import("node:fs");
      try { unlinkSync(keyPath); } catch {}
      try { unlinkSync(pubPath); } catch {}
    }
    const result = await runCommand("ssh-keygen", args, { ...process.env, PATH: augmentedPath() }, 15_000);
    if (result.code !== 0) {
      throw new Error(result.stderr.trim() || "Failed to generate SSH key");
    }
  }
  try { chmodSync(keyPath, 0o600); } catch {}
  return { publicKey: readFileSync(pubPath, "utf8").trim(), name: "id_ed25519.pub" };
}

export async function importVpsSshKey(privateKeyPem: string): Promise<{ name: string; publicKey: string | null }> {
  const trimmed = privateKeyPem.trim();
  if (!/^-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]+-----END [A-Z0-9 ]*PRIVATE KEY-----$/.test(trimmed)) {
    throw Object.assign(new Error("Invalid private key format (expected PEM / OpenSSH private key block)"), { status: 400 });
  }
  const sshDir = join(DATA_DIR, VPS_SSH_DIR);
  mkdirSync(sshDir, { recursive: true, mode: 0o700 });
  const isRsa = trimmed.includes("RSA PRIVATE KEY");
  const fileName = isRsa ? "id_rsa" : "id_ed25519";
  const keyPath = join(sshDir, fileName);
  const pubPath = `${keyPath}.pub`;
  writeFileSync(keyPath, `${trimmed}\n`, { mode: 0o600 });
  try { chmodSync(keyPath, 0o600); } catch {}

  let publicKey: string | null = null;
  try {
    if (process.platform === "android") {
      const launch = await vpsSshLaunch(["-V"]);
      const linuxDir = process.env.OMB_ANDROID_LINUX_DIR;
      const rootfs = process.env.OMB_ANDROID_ROOTFS;
      if (linuxDir && rootfs) {
        const res = await runCommand(launch.command, [
          "-R", rootfs, "-0",
          "-b", `${rootfs}/etc/passwd:/etc/passwd`,
          "-b", `${sshDir}:/${sshDir.replace(/^\//, "")}`,
          "-w", "/root", "/bin/bash", "-lc",
          `ssh-keygen -y -f ${shellQuote(keyPath)}`,
        ], launch.env, 10_000);
        if (res.code === 0 && res.stdout.trim()) {
          publicKey = res.stdout.trim();
          writeFileSync(pubPath, `${publicKey}\n`, { mode: 0o644 });
        }
      }
    } else {
      const res = await runCommand("ssh-keygen", ["-y", "-f", keyPath], { ...process.env, PATH: augmentedPath() }, 10_000);
      if (res.code === 0 && res.stdout.trim()) {
        publicKey = res.stdout.trim();
        writeFileSync(pubPath, `${publicKey}\n`, { mode: 0o644 });
      }
    }
  } catch {
    // Public key derivation is best-effort; private key is already saved.
  }
  prepareVpsSsh(DATA_DIR, augmentedPath());
  return { name: fileName, publicKey };
}

export async function testVpsSshConnection(rawTarget: string): Promise<VpsSshTestResult> {
  const target = rawTarget.trim();
  if (!isValidVpsSshTarget(target)) {
    throw Object.assign(new Error("Invalid SSH target (must be user@host, user@host:port, or SSH config alias)"), { status: 400 });
  }
  const port = isValidSshUserHost(target) ? vpsSshPort(target) : null;
  const hostTarget = port === null ? target : target.slice(0, target.lastIndexOf(":"));
  const probeCmd = 'echo "__OMB_SSH_OK__"; if command -v docker >/dev/null 2>&1; then docker info --format "{{.ServerVersion}}" 2>&1 || echo "__OMB_DOCKER_DENIED__"; else echo "__OMB_NO_DOCKER__"; fi';

  const baseArgs = [
    "-o", "BatchMode=yes",
    "-o", "ConnectTimeout=8",
    "-o", "StrictHostKeyChecking=accept-new",
    ...(process.platform === "android" ? vpsIdentityArgsFor(join(DATA_DIR, VPS_SSH_DIR)) : []),
    ...(port === null ? [] : ["-p", String(port)]),
    hostTarget,
    probeCmd,
  ];

  try {
    let result: { code: number | null; stdout: string; stderr: string };
    if (process.platform === "win32") {
      result = await runCommand("ssh", baseArgs, { ...process.env, PATH: augmentedPath() }, 15_000);
    } else {
      const launch = await vpsSshLaunch(baseArgs);
      result = await runCommand(launch.command, launch.args, launch.env, 15_000);
    }

    const combinedErr = result.stderr.trim();
    const lines = result.stdout.split(/\r?\n/).map((line) => line.trim()).filter(Boolean);
    const sshOk = lines.includes("__OMB_SSH_OK__");

    if (!sshOk) {
      const lower = combinedErr.toLowerCase();
      let hint: string | null = null;
      if (lower.includes("permission denied")) {
        hint = "Public key rejected. Copy the app's public key into ~/.ssh/authorized_keys on the remote host, or import your private key.";
      } else if (lower.includes("could not resolve hostname")) {
        hint = "Check the hostname or IP address.";
      } else if (lower.includes("connection refused") || lower.includes("timed out") || lower.includes("no route to host")) {
        hint = "Check that the server is running, SSH is listening on the port, and firewalls allow your connection.";
      } else if (lower.includes("host key verification failed")) {
        hint = "Host key mismatch detected in known_hosts.";
      }
      return {
        target,
        sshReachable: !lower.includes("timed out") && !lower.includes("could not resolve") && !lower.includes("connection refused"),
        authOk: false,
        dockerAvailable: false,
        dockerVersion: null,
        error: combinedErr.slice(-400) || `SSH exited with code ${result.code ?? "unknown"}`,
        hint,
      };
    }

    if (lines.includes("__OMB_NO_DOCKER__")) {
      return {
        target,
        sshReachable: true,
        authOk: true,
        dockerAvailable: false,
        dockerVersion: null,
        error: "Connected via SSH, but Docker is not installed on the remote host.",
        hint: "Install Docker on the remote Linux host (e.g. curl -fsSL https://get.docker.com | sh) and add your user to the docker group.",
      };
    }

    const dockerDenied = lines.some((l) => l === "__OMB_DOCKER_DENIED__" || l.toLowerCase().includes("permission denied"));
    if (dockerDenied) {
      return {
        target,
        sshReachable: true,
        authOk: true,
        dockerAvailable: false,
        dockerVersion: null,
        error: "Connected via SSH, but this user cannot access the Docker daemon.",
        hint: "Run `sudo usermod -aG docker $USER` on the remote host and reconnect.",
      };
    }

    const versionLine = lines.find((l) => l !== "__OMB_SSH_OK__" && /^\d+\.\d+/.test(l)) ?? null;
    return {
      target,
      sshReachable: true,
      authOk: true,
      dockerAvailable: true,
      dockerVersion: versionLine,
      error: null,
      hint: null,
    };
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    return {
      target,
      sshReachable: false,
      authOk: false,
      dockerAvailable: false,
      dockerVersion: null,
      error: message,
      hint: "Verify the host, port, and network connectivity.",
    };
  }
}
