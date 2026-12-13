import { spawnSync } from "node:child_process";
import { mkdtempSync, rmSync, symlinkSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

const cwd = fileURLToPath(new URL("../apps/MoPlayer iphone ios/", import.meta.url));
for (const [command, ...args] of [
  ["flutter", "pub", "get"],
  ["dart", "format", "--output=none", "--set-exit-if-changed", "lib", "test"],
  ["flutter", "analyze"],
  ["flutter", "test"],
]) {
  const windows = process.platform === "win32";
  // Flutter 3.47.4 counts characters instead of UTF-8 bytes in the LSP header.
  // Analyze the same sources through an ASCII path on localized Linux desktops.
  if (process.platform === "linux" && args[0] === "analyze" && /[^\x00-\x7f]/.test(cwd)) {
    const dir = mkdtempSync(join(tmpdir(), "moplayer-analyze-"));
    try {
      const project = join(dir, "ios");
      symlinkSync(cwd, project, "dir");
      const result = spawnSync(command, [...args, "--no-pub", project], {
        cwd: dir, stdio: "inherit",
      });
      if (result.error) throw result.error;
      if (result.status !== 0) {
        process.exitCode = result.status ?? 1;
        break;
      }
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
    continue;
  }
  const result = spawnSync(
    windows ? "cmd.exe" : command,
    windows ? ["/d", "/c", `${command}.bat`, ...args] : args,
    { cwd, stdio: "inherit", env: process.env },
  );
  if (result.error) console.error(`Unable to launch ${command}: ${result.error.message}`);
  if (result.status !== 0) process.exit(result.status ?? 1);
}
