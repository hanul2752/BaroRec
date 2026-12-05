# 바로녹화 (BaroRec)

> PC(Windows) 버전은 [`desktop/`](desktop/README.md) 폴더에 있습니다.

간편한 Android 화면 녹화 앱. 원본 BaroRecorder 0.1.10의 기능을 새로 구현하고 UI를 다시 디자인했습니다.

## 기능
- 화면 녹화 (720p / 1080p, 30 / 60fps, 인코더 지원 범위에 맞춰 자동 조정)
- 마이크 소리 녹음, 내부 소리(앱 재생 소리) 녹음, 둘을 섞어서 녹음
- 페이스캠: 전면 카메라를 원형으로 띄워 함께 녹화 (이동, 크기 3단계, 숨기기)
- 3초 카운트다운
- 화면에 그리기 (녹화 중 펜으로 표시)
- 화면이 회전해도 계속 녹화 (설정으로 저장 후 종료도 가능)
- 빠른 설정 타일: 알림창에서 바로 녹화 시작·종료
- 녹화 시간 제한 (5·10·30·60분 후 자동 저장)
- 화면이 꺼지면 일시정지, 잠금 해제 후 이어서 녹화
- 플로팅 메뉴: 일시정지 / 다시 시작, 그리기, 종료·저장, 접기·이동(가장자리에 붙음)
- 알림 제어: 일시정지, 종료·저장
- 안전 종료: 저장 공간 250MB 미만, 파일 크기 한도, 화면 방향·비율 변경, 화면 공유 종료, 앱 종료 시 자동 저장
- 내 영상: 썸네일 목록, 재생, 공유, 삭제
- 영상 자르기: 필름스트립에서 구간 선택, 사본 저장 또는 원본 덮어쓰기 (재인코딩 없음)
- 용량 줄이기 (화질 유지 / 1080p 다시 인코딩), GIF 만들기 (10초 이하), 장면을 사진으로 저장
- 다른 영상 불러와서 자르기
- 도움말: 사용 방법, 문제 해결, 현재 버전 표시, 자동 업데이트(GitHub Releases)

영상은 `Movies/BaroRec`, 사진과 GIF는 `Pictures/BaroRec`에 저장됩니다.

## 빌드
- 요구 사항: Android SDK 35, JDK 17
- `./gradlew assembleDebug`
- minSdk 29 (Android 10), targetSdk 35
- AndroidX 등 외부 라이브러리 없이 Android 프레임워크와 Kotlin 표준 라이브러리만 사용

## 자동 업데이트 배포 방법
앱은 시작할 때(최대 6시간에 한 번) `https://api.github.com/repos/hanul2752/BaroRec/releases/latest`를 확인합니다.
새 버전이 있으면 APK를 미리 받아 두고 설치를 묻습니다. 설치 확인은 Android 정책상 사용자가 한 번 눌러야 합니다.

### 배포 순서 (자동 릴리스)
1. `app/build.gradle.kts`에서 `versionCode`를 1 올리고, `versionName`을 **주.부.수**로 올립니다.
   기능 추가는 가운데(`1.24.0` → `1.25.0`), 버그 수정은 마지막(`1.24.0` → `1.24.1`) 숫자를 올립니다.
2. `RELEASE_NOTES.md`에 이번 버전의 변경 사항을 적습니다. 앱 도움말의 "변경 사항"에 그대로 표시됩니다.
3. 기본 브랜치에 push합니다. GitHub Actions(`.github/workflows/release.yml`)가 아직 릴리스되지 않은 버전이면
   서명된 APK를 빌드해 태그 `v<versionName>`과 Release를 자동으로 만듭니다. 이미 릴리스된 버전이면 빌드만 확인합니다.
   (`v1.24.1` 같은 태그를 직접 push해도 릴리스됩니다.)

### 처음 한 번: 서명 키 시크릿 등록
저장소 Settings → Secrets and variables → Actions → New repository secret에서 아래 4개를 추가합니다.
**모든 버전은 같은 키로 서명해야** 기존 앱 위에 업데이트됩니다.

| 이름 | 값 |
|---|---|
| `BAROREC_KEYSTORE_BASE64` | `base64 -w0 barorec-signing.jks` 출력 (macOS: `base64 -i barorec-signing.jks`) |
| `BAROREC_KEYSTORE_PASSWORD` | 키스토어 비밀번호 |
| `BAROREC_KEY_ALIAS` | 키 별칭 |
| `BAROREC_KEY_PASSWORD` | 키 비밀번호 |

저장소는 **공개** 상태여야 앱이 릴리스를 읽을 수 있습니다.
