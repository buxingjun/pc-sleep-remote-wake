"use strict";

const NTFY = "https://ntfy.sh/";
const TOKEN = /^[A-Za-z0-9_-]{43}$/;
const WAIT_MS = 18000;
const encoder = new TextEncoder();
const messages = new Map([
  ["sent", "辅助机已提交唤醒包。请等电脑恢复后再连接。"],
  ["no-lan", "辅助机未找到同网段连接。请检查辅助机的 Wi-Fi 和电脑 IPv4。"],
  ["failed", "辅助机发包失败。请在辅助机上查看局域网发包提示。"],
]);

function b64url(bytes) {
  return btoa(String.fromCharCode(...bytes)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function fromB64url(value) {
  const decoded = atob(value.replace(/-/g, "+").replace(/_/g, "/"));
  return Uint8Array.from(decoded, letter => letter.charCodeAt(0));
}

function readPairingKey(input) {
  let encoded = input.trim();
  if (!TOKEN.test(encoded)) {
    try {
      const link = new URL(encoded);
      encoded = new URLSearchParams(link.hash.slice(1)).get("k") ?? "";
    } catch {
      encoded = "";
    }
  }
  if (!TOKEN.test(encoded) || b64url(fromB64url(encoded)) !== encoded) {
    throw new Error("请粘贴辅助机复制的完整唤醒链接，或有效的配对密钥。");
  }
  return encoded;
}

async function topic(purpose, encodedKey) {
  const data = encoder.encode("pc-wake-v1/" + purpose + "/" + encodedKey);
  const hash = new Uint8Array(await crypto.subtle.digest("SHA-256", data));
  return "pcw-" + Array.from(hash.slice(0, 22), byte => byte.toString(16).padStart(2, "0")).join("");
}

function now() {
  return Math.floor(Date.now() / 1000);
}

async function signedWake(key, requestId) {
  const payload = "w1." + now() + "." + requestId;
  const bytes = await crypto.subtle.sign("HMAC", key, encoder.encode(payload));
  return payload + "." + b64url(new Uint8Array(bytes));
}

async function verifyAcknowledgement(data, requestId, key) {
  let event;
  try {
    event = JSON.parse(data);
  } catch {
    return null;
  }
  if (event?.event !== "message" || typeof event.message !== "string" || event.message.length > 120) {
    return null;
  }
  const parts = event.message.split(".");
  const [type, timestamp, nonce, status, signature] = parts;
  const time = now();
  if (parts.length !== 5 || type !== "a1" || nonce !== requestId || !/^\d{10}$/.test(timestamp)
      || Number(timestamp) < time - 40 || Number(timestamp) > time + 8
      || !messages.has(status) || !TOKEN.test(signature)) {
    return null;
  }
  const payload = parts.slice(0, 4).join(".");
  const valid = await crypto.subtle.verify("HMAC", key, fromB64url(signature), encoder.encode(payload));
  return valid ? status : null;
}

async function wake(encodedKey, setStatus) {
  const [key, command, reply] = await Promise.all([
    crypto.subtle.importKey("raw", fromB64url(encodedKey),
      { name: "HMAC", hash: "SHA-256" }, false, ["sign", "verify"]),
    topic("wake", encodedKey),
    topic("ack", encodedKey),
  ]);
  const requestId = b64url(crypto.getRandomValues(new Uint8Array(16)));
  const cancel = new AbortController();
  const stream = new EventSource(NTFY + reply + "/sse");
  let timer;
  let published = false;
  const waiting = "唤醒指令已提交，尚未收到回执。请查看辅助机的后台接收状态。";
  try {
    return await new Promise((resolve, reject) => {
      timer = setTimeout(() => {
        reject(new Error(published ? waiting : "连接唤醒服务超时。请检查本机网络。"));
      }, WAIT_MS);
      const publish = async ({ data }) => {
        if (!data) return; // Wait for ntfy's open event after the HTTP connection opens.
        stream.removeEventListener("open", publish);
        try {
          const body = await signedWake(key, requestId);
          const response = await fetch(NTFY + command + "?firebase=no", {
            method: "POST",
            body,
            credentials: "omit",
            redirect: "error",
            signal: cancel.signal,
          });
          if (!response.ok) throw new Error("publish failed");
          published = true;
          if (!cancel.signal.aborted) setStatus("已发送，正在等辅助机回执…");
        } catch {
          reject(new Error("唤醒指令提交失败。请检查本机和唤醒服务的连接。"));
        }
      };
      stream.addEventListener("open", publish);
      stream.addEventListener("message", async ({ data }) => {
        try {
          const result = await verifyAcknowledgement(data, requestId, key);
          if (result !== null) resolve(result);
        } catch {
          reject(new Error("无法校验辅助机回执。请刷新页面后重试。"));
        }
      });
      stream.addEventListener("error", () => {
        reject(new Error(published ? waiting : "唤醒服务连接失败。请检查本机网络。"));
      });
    });
  } finally {
    clearTimeout(timer);
    cancel.abort();
    stream.close();
  }
}

const form = document.getElementById("wake-form");
const pairing = document.getElementById("pairing");
const button = document.getElementById("wake-button");
const status = document.getElementById("status");
const setStatus = message => { status.textContent = message; };

form.addEventListener("submit", async event => {
  event.preventDefault();
  if (button.disabled) return;
  if (!window.isSecureContext || !crypto.subtle) {
    setStatus("请用 127.0.0.1 的本机地址或 HTTPS 打开此页面。");
    return;
  }
  button.disabled = true;
  pairing.readOnly = true;
  setStatus("正在连接唤醒服务…");
  try {
    const result = await wake(readPairingKey(pairing.value), setStatus);
    setStatus(messages.get(result));
  } catch (error) {
    setStatus(error.message);
  } finally {
    pairing.readOnly = false;
    button.disabled = false;
  }
});
