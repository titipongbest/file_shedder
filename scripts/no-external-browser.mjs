import { readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const file = join(
  dirname(fileURLToPath(import.meta.url)),
  "../node_modules/@capacitor/android/capacitor/src/main/java/com/getcapacitor/Bridge.java",
);
const src = readFileSync(file, "utf8");
const start = src.indexOf("if (!isAllowedOrigin(url))");
const end = start < 0 ? -1 : src.indexOf("return false;", start);
if (start < 0 || end < 0) {
  console.error("Could not find launchIntent browser handoff in Bridge.java");
  process.exit(1);
}
const block = src.slice(start, end);
if (!block.includes("ACTION_VIEW")) {
  console.log("Bridge.java already stays inside the app");
  process.exit(0);
}
const replacement = `if (!isAllowedOrigin(url)) {
            // Stay in the app. Phones with no default browser otherwise show
            // "No browser app available" and leave ASH.
            return true;
        }
        `;
writeFileSync(file, src.slice(0, start) + replacement + src.slice(end));
console.log("Patched Bridge.java");
