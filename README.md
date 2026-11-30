# ShadowCast Recorder (Fabric, Minecraft 1.21.4)

Simple in-game video recorder. Video only (no sound yet). No extra programs needed.

## Buttons
- Title screen and Esc (pause) menu, top-left corner:
  - not recording: **Record**
  - recording: **Stop** and **Pause** (becomes **Resume**)
- Title screen also has **Open folder** and **Set folder**.
- Stop = the MP4 file is saved.

## Settings (config/shadowcast_recorder.json, created on first start)
- folder: where videos are saved ("" = .minecraft/recordings)
- fps: 5 to 60 (default 30)
- scaleDown: 1 = full window size, 2 = half size (lighter on weak PCs/phones)
- jpegQuality: 30 to 100 (default 85). Higher = better picture, much bigger file
- bufferFrames, threads: advanced

## Notes
- Video is Motion-JPEG inside an MP4 file: files are big. VLC plays it. Some default players may not.
- HD + 60 FPS will lower the game FPS on weak PCs. Use fps 30 and scaleDown 2 if the game lags.
- If the game crashes while recording, that video can be broken. Always press Stop.

## Build (no install needed): GitHub Actions
1. Make a free GitHub account, create a new repository, upload ALL files of this folder.
   (The file .github/workflows/build.yml must be there.)
2. Open the repository -> Actions tab -> build -> Run workflow.
3. When it finishes (green tick), open the run and download the artifact "shadowcast-recorder-jar".
4. Unzip it. Use shadowcast-recorder-1.0.0.jar (NOT the -sources jar).
5. Put the jar in the mods folder together with Fabric Loader and Fabric API for 1.21.4.
