# YipSnap

Android app that puts a 3D avatar head over your face, live, in recordings and pictures, and in videos and photos you already have. Everything runs on your phone, and the app has no internet access.
No avatar is included: add your own FBX (VRChat avatars) or VRM (VTuber avatars) with face tracking blendshapes; the app takes only the head from it. Ready-made head files (GLB) work too. Do not commit avatar files here.

[Download the app](https://github.com/NaNvr-uwu/YipSnap/releases/download/native-app/yipsnap.apk) (test version, Android 10 or newer)

- `android/`: the app
- `face_landmarker.bin`: the face tracking model, built into the app
- `index.html`, `icon.png`, `sw.js`: the download page. It replaced an earlier web version, which is in the history up to commit b42c0c7.

Libraries: MediaPipe Tasks Vision (Apache-2.0). Font: Outfit (OFL).
