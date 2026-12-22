// Runs the face tracker off the main thread so drawing stays smooth.
let tracker = null, last = 0, base = 0;
const url = p => new URL(p, self.location.href).href;
// Average colour of the picture, and which side of the face is brighter (-1 to 1, + is picture right).
let eye = null;
function light(bitmap, face) {
  eye ??= new OffscreenCanvas(48, 48).getContext('2d', { willReadFrequently: true });
  eye.drawImage(bitmap, 0, 0, 48, 48);
  const d = eye.getImageData(0, 0, 48, 48).data, c = [0, 0, 0];
  for (let i = 0; i < d.length; i += 4) for (let k = 0; k < 3; k++) c[k] += d[i + k];
  const at = i => {
    const x = Math.round(face[i].x * 48), y = Math.round(face[i].y * 48); let v = 0, n = 0;
    for (let a = -1; a <= 1; a++) for (let b = -1; b <= 1; b++) if (x + a >= 0 && x + a < 48 && y + b >= 0 && y + b < 48) { const o = ((y + b) * 48 + x + a) * 4; v += d[o] * .3 + d[o + 1] * .59 + d[o + 2] * .11; n++; }
    return n ? v / n : 0;
  };
  let side = 0;
  if (face) { const l = at(50), r = at(280), s = l + r; side = s > 20 ? Math.max(-1, Math.min(1, (r - l) / s * 3)) : 0; if (face[280].x < face[50].x) side = -side; }
  return { c: c.map(v => v / (48 * 48 * 255)), side };
}
self.onmessage = async ({ data }) => {
  if (data.type === 'init') {
    try {
      const lib = await import(url('vision_bundle.js'));
      tracker?.close(); tracker = null;
      tracker = await lib.FaceLandmarker.createFromOptions(
        { wasmLoaderPath: url('vision_wasm_internal.js'), wasmBinaryPath: url('vision_wasm_internal.wasm') },
        { baseOptions: { modelAssetPath: url('face_landmarker.bin'), delegate: data.delegate }, runningMode: 'VIDEO', numFaces: 1, outputFaceBlendshapes: true, outputFacialTransformationMatrixes: true });
      self.postMessage({ type: 'ready' });
    } catch (e) { self.postMessage({ type: 'error', message: String(e?.message || e) }); }
    return;
  }
  const { bitmap, id, sent, clip } = data;
  try {
    const a = performance.now();
    // Clip frames carry their own time; live frames use the clock.
    if (clip === 0) base = last + 1000;
    last = Math.max(last + 1, clip === undefined ? a : base + clip);
    const r = tracker.detectForVideo(bitmap, last);
    const m = r.facialTransformationMatrixes[0]?.data;
    self.postMessage({ type: 'result', id, sent, cost: performance.now() - a, face: r.faceLandmarks[0] ?? null,
      light: data.wantLight ? light(bitmap, r.faceLandmarks[0]) : null,
      shapes: (r.faceBlendshapes[0]?.categories ?? []).map(c => [c.categoryName, c.score]), matrix: m ? Array.from(m) : null });
  } catch (e) { self.postMessage({ type: 'error', id, message: String(e?.message || e) }); }
  finally { bitmap.close(); }
};
