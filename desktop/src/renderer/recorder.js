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
  let cropped = null;

  const VIDEO_TYPES = ['video/webm;codecs=h264', 'video/webm;codecs=vp9', 'video/webm;codecs=vp8', 'video/webm'];
  const AV_TYPES = ['video/webm;codecs=h264,opus', 'video/webm;codecs=vp9,opus', 'video/webm;codecs=vp8,opus', 'video/webm'];

  /**
   * 영역 녹화: 화면 프레임에서 고른 영역만 잘라 새 영상 트랙으로 만든다.
   * crop은 화면 기준 DIP 좌표이고, 실제 프레임 크기에 맞춰 비율로 바꾼다.
   */
  function cropTrack(track, crop, fps) {
    const even = (v) => Math.max(0, Math.floor(v / 2) * 2);
    const rectFor = (fw, fh) => {
      const sx = fw / crop.displayW;
      const sy = fh / crop.displayH;
      const x = even(crop.x * sx);
      const y = even(crop.y * sy);
      return { x, y, width: Math.max(2, even(Math.min(crop.w * sx, fw - x))), height: Math.max(2, even(Math.min(crop.h * sy, fh - y))) };
    };
    if (typeof MediaStreamTrackProcessor === 'function' && typeof MediaStreamTrackGenerator === 'function') {
      const processor = new MediaStreamTrackProcessor({ track });
      const generator = new MediaStreamTrackGenerator({ kind: 'video' });
      processor.readable.pipeThrough(new TransformStream({
        transform(frame, controller) {
          try {
            const r = rectFor(frame.displayWidth, frame.displayHeight);
            const out = new VideoFrame(frame, { visibleRect: r, displayWidth: r.width, displayHeight: r.height });
            controller.enqueue(out);
          } catch (_) {
            // 프레임 하나를 못 자르면 건너뛴다.
          } finally {
            frame.close();
          }
        },
      })).pipeTo(generator.writable).catch(() => {});
      return { track: generator, stop: () => generator.stop() };
    }
    // 대체 경로: 캔버스에 잘라 그려서 녹화
    const src = document.createElement('video');
    src.muted = true;
    src.srcObject = new MediaStream([track]);
    src.play().catch(() => {});
    const s = track.getSettings();
    const r0 = rectFor(s.width || crop.displayW, s.height || crop.displayH);
    const canvas = document.createElement('canvas');
    canvas.width = r0.width;
    canvas.height = r0.height;
    const g = canvas.getContext('2d');
    const timer = setInterval(() => {
      if (src.readyState < 2) return;
      const r = rectFor(src.videoWidth, src.videoHeight);
      g.drawImage(src, r.x, r.y, r.width, r.height, 0, 0, canvas.width, canvas.height);
    }, 1000 / fps);
    const out = canvas.captureStream(fps).getVideoTracks()[0];
    return { track: out, stop: () => { clearInterval(timer); out.stop(); src.srcObject = null; } };
  }

  function maxSize(resolution, crop) {
    if (crop) return { w: 7680, h: 4320 }; // 영역 녹화는 원래 해상도로 잘라낸다
    if (resolution === 1080) return { w: 1920, h: 1080 };
    if (resolution === 720) return { w: 1280, h: 720 };
    return { w: 3840, h: 2160 };
  }

  async function captureScreen(opts, withAudio) {
    const { w, h } = maxSize(opts.resolution, opts.crop);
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
      let recordTrack = videoTrack;
      if (opts.crop) {
        cropped = cropTrack(videoTrack, opts.crop, opts.fps);
        recordTrack = cropped.track;
      }
      const tracks = [recordTrack];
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
      let pixels = (settings.width || 1920) * (settings.height || 1080);
      if (opts.crop) pixels = Math.max(320 * 240, pixels * ((opts.crop.w * opts.crop.h) / (opts.crop.displayW * opts.crop.displayH)));
      const bps = Math.max(4e6, Math.min(24e6, pixels * opts.fps * 0.12));
      // 키프레임을 2초마다 넣어 탐색·편집이 잘 되게 한다 (지원하는 경우).
      recorder = new MediaRecorder(mixed, {
        mimeType,
        videoBitsPerSecond: Math.round(bps),
        audioBitsPerSecond: 160000,
        videoKeyFrameIntervalDuration: 2000,
      });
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

      video.srcObject = new MediaStream([recordTrack]);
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
    if (cropped) cropped.stop();
    cropped = null;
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
