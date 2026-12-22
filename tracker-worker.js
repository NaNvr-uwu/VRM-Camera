// Runs the face tracker off the main thread so drawing stays smooth.
let tracker = null, last = 0, base = 0;
const url = p => new URL(p, self.location.href).href;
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
      shapes: (r.faceBlendshapes[0]?.categories ?? []).map(c => [c.categoryName, c.score]), matrix: m ? Array.from(m) : null });
  } catch (e) { self.postMessage({ type: 'error', id, message: String(e?.message || e) }); }
  finally { bitmap.close(); }
};
