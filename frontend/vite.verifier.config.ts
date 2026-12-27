import { defineConfig, type Plugin } from "vite";
import react from "@vitejs/plugin-react";

/** Puts the script and styles inside the page, so the checker is one file that opens from disk. */
const inline: Plugin = {
  name: "inline-everything",
  enforce: "post",
  generateBundle(_, bundle) {
    const page = Object.values(bundle).find((f) => f.fileName.endsWith(".html"));
    if (page?.type !== "asset") throw new Error("No page to inline into");
    let html = String(page.source).replace(/\s*<(script|link)[^>]*(src|href)="[^"]*"[^>]*>(<\/script>)?/g, "");
    let script = "";
    for (const f of Object.values(bundle)) {
      if (f === page) continue;
      // "</script" inside a string would end the tag early; "<\/script" is the same string to JavaScript.
      if (f.type === "chunk") script += f.code.replace(/<\/script/gi, "<\\/script");
      else if (f.fileName.endsWith(".css")) html = html.replace("</head>", () => `<style>${String(f.source)}</style></head>`);
      delete bundle[f.fileName];
    }
    page.source = html.replace("</body>", () => `<script type="module">${script}</script></body>`);
  },
};

export default defineConfig({
  plugins: [react(), inline],
  publicDir: false,
  build: { emptyOutDir: false, modulePreload: false, rollupOptions: { input: "verifier.html" } },
});
