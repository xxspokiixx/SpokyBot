import { androidBridge } from "./android-bridge";

const SIZE = 96;

async function rasterize(node: Element): Promise<string | null> {
  const canvas = document.createElement("canvas");
  canvas.width = SIZE;
  canvas.height = SIZE;
  const ctx = canvas.getContext("2d");
  if (!ctx) return null;
  const img = node.querySelector("img");
  const svg = node.querySelector("svg");
  let src = "";
  if (img?.getAttribute("src")) {
    src = new URL(img.getAttribute("src")!, location.href).href;
  } else if (svg) {
    const clone = svg.cloneNode(true) as SVGSVGElement;
    clone.setAttribute("width", String(SIZE));
    clone.setAttribute("height", String(SIZE));
    const xml = new XMLSerializer().serializeToString(clone);
    const bytes = new TextEncoder().encode(xml);
    let binary = "";
    for (const byte of bytes) binary += String.fromCharCode(byte);
    src = `data:image/svg+xml;base64,${btoa(binary)}`;
  } else return null;
  return await new Promise<string | null>((resolve) => {
    const image = new Image();
    image.onload = () => {
      ctx.drawImage(image, 0, 0, SIZE, SIZE);
      resolve(canvas.toDataURL("image/png"));
    };
    image.onerror = () => resolve(null);
    image.src = src;
  });
}

/** Sends the sidebar's rendered bot faces to the native floating bubbles. */
export async function publishAndroidAvatars(): Promise<void> {
  const bridge = androidBridge();
  if (!bridge?.setBotAvatars) return;
  const faces: Record<string, string> = {};
  for (const node of document.querySelectorAll("[data-bot-avatar]")) {
    const id = node.getAttribute("data-bot-avatar");
    if (!id || faces[id]) continue;
    const data = await rasterize(node).catch(() => null);
    if (data) faces[id] = data;
  }
  if (Object.keys(faces).length) bridge.setBotAvatars(JSON.stringify(faces));
}
