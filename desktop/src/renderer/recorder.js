'use strict';
// 숨은 녹화 창: 화면을 캡처해 MediaRecorder로 녹화하고, 조각을 메인 프로세스로 보낸다.
(() => {
  const api = window.baro.recorder;
  const video = document.getElementById('video');
  const sample = document.getElementById('sample');
  const sampleCtx = sample.getContext('2d', { willReadFrequently: true });

  let streams = [];
  let audioCtx = null;
  let recorder = null;
  let mimeType = '';
  let sending = Promise.resolve();
  let blackStreak = 0;
  let secure = false;
  let sampleTimer = 0;
  let stopping = false;

  const VIDEO_TYPES = ['video/webm;codecs=h264', 'video/webm;codecs=vp9', 'video/webm;codecs=vp8', 'video/webm'];
  const AV_TYPES = ['video/webm;codecs=h264,opus', 'video/webm;codecs=vp9,opus', 'video/webm;codecs=vp8,opus', 'video/webm'];

  function maxSize(resolution) {
    if (resolution === 1080) return { w: 1920, h: 1080 };
    if (resolution === 720) return { w: 1280, h: 720 };
    return { w: 3840, h: 2160 };
  }

  async function captureScreen(opts, withAudio) {
    const { w, h } = maxSize(opts.resolution);
    const video = {
      mandatory: {
        chromeMediaSource: 'desktop',
        chromeMediaSourceId: opts.sourceId,
        maxWidth: w,
        maxHeight: h,
        maxFrameRate: opts.fps,
        minFrameRate: Math.min(15, opts.fps),
      },
    };
    const audio = withAudio ? { mandatory: { chromeMediaSource: 'desktop' } } : false;
    return navigator.mediaDevices.getUserMedia({ audio, video });
  }

  async function begin(opts) {
    stopping = false;
    secure = false;
    blackStreak = 0;
    try {
      let screenStream;
      let systemAudio = false;
      if (opts.systemAudio) {
        try {
          screenStream = await captureScreen(opts, true);
          systemAudio = screenStream.getAudioTracks().length > 0;
        } catch (_) {
          screenStream = null; // 시스템 소리를 못 받는 환경이면 영상만
        }
      }
      if (!screenStream) screenStream = await captureScreen(opts, false);
      streams.push(screenStream);

      let micStream = null;
      if (opts.mic) {
        try {
          micStream = await navigator.mediaDevices.getUserMedia({
            audio: {
              deviceId: opts.micDeviceId && opts.micDeviceId !== 'default' ? { exact: opts.micDeviceId } : undefined,
              echoCancellation: true,
              noiseSuppression: true,
            },
          });
          streams.push(micStream);
        } catch (_) {
          micStream = null;
        }
      }

      const videoTrack = screenStream.getVideoTracks()[0];
      videoTrack.addEventListener('ended', () => {
        if (!stopping) api.ended();
      });
      const tracks = [videoTrack];
      const audioInputs = [];
      if (systemAudio) audioInputs.push(new MediaStream(screenStream.getAudioTracks()));
      if (micStream) audioInputs.push(micStream);
      if (audioInputs.length > 0) {
        audioCtx = new AudioContext({ sampleRate: 48000 });
        const dest = audioCtx.createMediaStreamDestination();
        for (const s of audioInputs) audioCtx.createMediaStreamSource(s).connect(dest);
        tracks.push(dest.stream.getAudioTracks()[0]);
      }
      const mixed = new MediaStream(tracks);
      const types = audioInputs.length > 0 ? AV_TYPES : VIDEO_TYPES;
      mimeType = types.find((t) => MediaRecorder.isTypeSupported(t)) || '';

      const settings = videoTrack.getSettings();
      const pixels = (settings.width || 1920) * (settings.height || 1080);
      const bps = Math.max(4e6, Math.min(24e6, pixels * opts.fps * 0.12));
      recorder = new MediaRecorder(mixed, { mimeType, videoBitsPerSecond: Math.round(bps), audioBitsPerSecond: 160000 });
      recorder.ondataavailable = (e) => {
        if (!e.data || e.data.size === 0) return;
        const blob = e.data;
        sending = sending.then(async () => api.chunk(await blob.arrayBuffer()));
      };
      recorder.onstop = async () => {
        await sending;
        cleanup();
        api.stopped({ mimeType });
      };
      recorder.onerror = (e) => {
        if (!stopping) api.failed((e.error && e.error.message) || 'recorder error');
      };

      video.srcObject = new MediaStream([videoTrack]);
      await video.play().catch(() => {});
      recorder.start(1000);
      sampleTimer = setInterval(checkBlack, 2500);
    } catch (e) {
      cleanup();
      api.failed(e && e.message ? e.message : String(e));
    }
  }

  function cleanup() {
    clearInterval(sampleTimer);
    sampleTimer = 0;
    for (const s of streams) s.getTracks().forEach((t) => t.stop());
    streams = [];
    if (audioCtx) audioCtx.close().catch(() => {});
    audioCtx = null;
    video.srcObject = null;
    recorder = null;
  }

  /** 보호된 화면 안내: 3번 연속(약 7초) 화면의 97% 이상이 완전히 검으면 알린다. */
  function checkBlack() {
    if (!recorder || recorder.state !== 'recording' || video.readyState < 2) return;
    sampleCtx.drawImage(video, 0, 0, sample.width, sample.height);
    const data = sampleCtx.getImageData(0, 0, sample.width, sample.height).data;
    let black = 0;
    for (let i = 0; i < data.length; i += 4) if (data[i] < 10 && data[i + 1] < 10 && data[i + 2] < 10) black++;
    const isBlack = black / (data.length / 4) >= 0.97;
    if (isBlack) {
      blackStreak++;
      if (blackStreak >= 3 && !secure) {
        secure = true;
        api.secure();
      }
    } else {
      blackStreak = 0;
      if (secure) {
        secure = false;
        api.secureCleared();
      }
    }
  }

  function capture() {
    if (!recorder || video.readyState < 2) return api.captured('');
    const c = document.createElement('canvas');
    c.width = video.videoWidth;
    c.height = video.videoHeight;
    c.getContext('2d').drawImage(video, 0, 0);
    api.captured(c.toDataURL('image/png'));
  }

  api.onBegin(begin);
  api.onPause(() => recorder && recorder.state === 'recording' && recorder.pause());
  api.onResume(() => recorder && recorder.state === 'paused' && recorder.resume());
  api.onStop(() => {
    stopping = true;
    if (recorder && recorder.state !== 'inactive') recorder.stop();
    else {
      cleanup();
      api.stopped({ mimeType });
    }
  });
  api.onCapture(capture);
})();
