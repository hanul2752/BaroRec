# 바로녹화 PC (Windows)

Windows 10/11용 화면 녹화 앱. Electron + FFmpeg.

## 기능
- 녹화 범위: **화면 전체 / 영역 지정(드래그로 선택) / 프로그램(창)만**, 원본 / 1080p / 720p, 30 / 60fps, MP4(H.264) 저장
- 시스템 소리 + 마이크 함께 녹음
- 3초 카운트다운, 녹화 시간 제한, 잠금·절전 시 자동 일시정지
- 제어 패널: 일시정지, 캡처, 그리기 도구, 종료 (녹화 영상에는 찍히지 않음)
- **Ctrl + 오른쪽 드래그로 화면에 그리기**: 펜, 형광펜, 직선, 화살표, 사각형, 원 (Shift로 반듯하게), 색 6가지, 굵기 3단계
- 단축키: `Alt+F9` 시작·종료, `Alt+F10` 일시정지, `Alt+F11` 캡처, `Alt+F12` 그림 지우기
- 창을 닫아도 트레이에서 녹화 계속
- 보호된 화면이 검게 녹화되면 안내
- 내 영상: 재생, 정확한 앞뒤 자르기(사본·덮어쓰기), GIF(10초 이하), 용량 줄이기(화질 유지 / 1080p), 폴더 열기, 삭제(휴지통)
- 자동 업데이트 (GitHub Releases의 `desktop-v*` 태그)

영상은 `동영상\BaroRec`(설정에서 변경 가능), 캡처와 GIF는 `사진\BaroRec`에 저장됩니다.

## 개발
```bash
cd desktop
npm install
npm start        # 실행
npm test         # 단위 테스트
npm run dist     # Windows 설치 파일 (Windows에서)
```

## 배포
1. `desktop/package.json`의 `version`을 **주.부.수**로 올립니다 (기능 추가 `1.1.0`, 버그 수정 `1.0.1`).
2. `desktop/RELEASE_NOTES.md`에 변경 사항을 적습니다. 앱 도움말에 표시됩니다.
3. 기본 브랜치에 push하면 `.github/workflows/desktop-release.yml`이 Windows에서 설치 파일을 빌드해
   태그 `desktop-v<version>`으로 Release를 만듭니다. 안드로이드 업데이트와 섞이지 않도록 '최신 릴리스'로 표시하지 않습니다.

코드 서명 인증서가 없어 처음 설치할 때 Windows가 '알 수 없는 게시자' 경고를 띄웁니다. '추가 정보 → 실행'을 누르면 됩니다.

설치 파일에 포함되는 FFmpeg(ffmpeg-static)는 GPL 라이선스입니다.
