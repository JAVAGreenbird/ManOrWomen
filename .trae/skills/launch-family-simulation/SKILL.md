---
name: launch-family-simulation
description: Launch the JavaFX family simulation GUI (FamilySimulation.java) on Windows. Use when the user says 执行/启动/运行 the family simulation or asks to open its interface. Do not use for other JavaFX apps or headless runs.
---

# Launch Family Simulation

Start the JavaFX window for `FamilySimulation.java` in this repo.

## Procedure

1. **Check for an existing window.** List java processes whose `MainWindowTitle` equals `Family 家庭配对模拟`. If one exists, report its PID and do not launch a second copy.

2. **Compile** (run from `f:\MyProject\video`):
   ```powershell
   javac --module-path "E:\study\javafx-sdk-17.0.9\lib" --add-modules javafx.controls -encoding UTF-8 FamilySimulation.java
   ```
   `-encoding UTF-8` is required (source contains Chinese and the 🏆 symbol).

3. **Launch via `Start-Process`** — never use `run_in_background` for this GUI app, because a background process does not get an interactive desktop session and JavaFX exits silently with code 0.
   ```powershell
   $java = (Get-Command java).Source
   Start-Process -FilePath $java -ArgumentList @(
     "-Dprism.order=sw",
     "--module-path","E:\study\javafx-sdk-17.0.9\lib",
     "--add-modules","javafx.controls",
     "FamilySimulation"
   ) -WorkingDirectory "f:\MyProject\video" -PassThru
   ```

4. **`-Dprism.order=sw`** forces software rendering; without it the NVIDIA driver crashes on this machine and the window fails to open.

5. **Verify** by sleeping 5 seconds and reading `MainWindowTitle` of the started process; it must be `Family 家庭配对模拟` and `HasExited` must be false.

## Notes

- Java: JDK 17.0.8. JavaFX SDK 17.0.9 at `E:\study\javafx-sdk-17.0.9\lib`.
- The `-Dprism.order=sw` argument must be passed as a single element in the `-ArgumentList` array; do not let PowerShell split it.
