// s1-gif-test.mjs — S1 only plays files on Jeejio's own storage: upload, then play.
//   bun --env-file=.env scripts/s1-gif-test.mjs [gif-url]
import { BubbleBot } from "@jeejio-bubble/bot";
import { uploadBufferFile } from "@jeejio-bubble/bot/sdk/InputFile.js";
import PixelMugS1 from "@jeejio-bubble/bot/devices/PixelMugS1_1.0.js";

const src = process.argv[2] ?? "https://cdn.jsdelivr.net/gh/TommyEneroth/pixelmug-glucose-bot@main/packs/emoji-dark/happy.gif";
const bot = new BubbleBot(process.env.BOT_TOKEN);
const mug = new PixelMugS1();
bot.registerDevices([mug]);
await bot.start();
const chat = { id: process.env.BUBBLE_CHAT_ID ?? "20877634123290771456", type: "private" };
const buf = Buffer.from(await (await fetch(src)).arrayBuffer());
const up = await uploadBufferFile(bot.api, buf, { name: "face.gif", mimeType: "image/gif" });
console.log("uploaded to", new URL(up.url).host, up.size, "bytes");
const res = await bot.callDevice(chat, mug,
  { method: "talPlayGif", params: { gifContent: { type: "image/gif", size: up.size, url: up.url } } },
  { to: { id: chat.id } });
console.log("mug:", res?.tal?.code, res?.tal?.message, JSON.stringify(res?.tal?.result));
process.exit(0);
