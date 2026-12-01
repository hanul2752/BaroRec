# 바로녹화 (BaroRec)

간편한 Android 화면 녹화 앱. 원본 BaroRecorder 0.1.10의 기능을 새로 구현하고 UI를 다시 디자인했습니다.

## 기능
- 화면 녹화 (720p / 1080p, 30 / 60fps, 인코더 지원 범위에 맞춰 자동 조정)
- 마이크 소리 녹음, 내부 소리(앱 재생 소리) 녹음, 둘을 섞어서 녹음
- 페이스캠: 전면 카메라를 원형으로 띄워 함께 녹화 (이동, 크기 3단계, 숨기기)
- 3초 카운트다운
- 빠른 설정 타일: 알림창에서 바로 녹화 시작·종료
- 녹화 시간 제한 (5·10·30·60분 후 자동 저장)
- 화면이 꺼지면 일시정지, 잠금 해제 후 이어서 녹화
- 플로팅 메뉴: 일시정지 / 다시 시작, 캡처(PNG), 종료·저장, 접기·이동(가장자리에 붙음)
- 알림 제어: 일시정지, 캡처, 종료·저장
- 안전 종료: 저장 공간 250MB 미만, 파일 크기 한도, 화면 방향·비율 변경, 화면 공유 종료, 앱 종료 시 자동 저장
- 내 영상: 썸네일 목록, 재생, 공유, 삭제
- 영상 자르기: 필름스트립에서 구간 선택, 사본 저장 또는 원본 덮어쓰기 (재인코딩 없음)
- 다른 영상 불러와서 자르기
- 도움말: 사용 방법, 문제 해결, 현재 버전 표시, 자동 업데이트(GitHub Releases)

영상은 `Movies/BaroRec`, 캡처는 `Pictures/BaroRec`에 저장됩니다.

## 빌드
- 요구 사항: Android SDK 35, JDK 17
- `./gradlew assembleDebug`
- minSdk 29 (Android 10), targetSdk 35
- AndroidX 등 외부 라이브러리 없이 Android 프레임워크와 Kotlin 표준 라이브러리만 사용

## 자동 업데이트 배포 방법
앱은 시작할 때(최대 6시간에 한 번) `https://api.github.com/repos/hanul2752/BaroRec/releases/latest`를 확인합니다.
새 버전이 있으면 APK를 미리 받아 두고 설치를 묻습니다. 설치 확인은 Android 정책상 사용자가 한 번 눌러야 합니다.

1. `app/build.gradle.kts`의 `versionCode`(정수, 반드시 증가)와 `versionName`을 올립니다. `versionName`은 **주.부.수** 세 숫자로 씁니다. 기능 추가는 가운데(`1.21.0` → `1.22.0`), 버그 수정은 마지막(`1.21.0` → `1.21.1`) 숫자를 올립니다.
2. **이전 버전과 같은 서명 키**로 APK를 빌드합니다. 키가 다르면 설치가 실패합니다.
3. GitHub에서 태그 `v<versionName>`(예: `v1.21.0`)으로 Release를 만들고 APK 파일을 첨부합니다.
   릴리스 본문은 앱에 "변경 사항"으로 표시됩니다.
4. 저장소가 **공개** 상태여야 앱이 릴리스를 읽을 수 있습니다.
   비공개로 유지하려면 APK 배포용 공개 저장소를 따로 만들고 `Updater.REPOSITORY`를 바꾸세요.

## 자동 릴리스 설정 (GitHub Actions)
`v1.21.0` 같은 태그를 push하면 `.github/workflows/release.yml`이 서명된 APK를 빌드해 Release에 올립니다.

1. 저장소 Settings → Secrets and variables → Actions → New repository secret에서 아래 4개를 추가합니다.

   | 이름 | 값 |
   |---|---|
   | `BAROREC_KEYSTORE_BASE64` | `base64 -w0 barorec-signing.jks` 출력 (macOS: `base64 -i barorec-signing.jks`) |
   | `BAROREC_KEYSTORE_PASSWORD` | 키스토어 비밀번호 |
   | `BAROREC_KEY_ALIAS` | 키 별칭 |
   | `BAROREC_KEY_PASSWORD` | 키 비밀번호 |

2. 새 버전 배포:
   ```bash
   # app/build.gradle.kts 에서 versionCode +1, versionName = "1.21.0"
   git commit -am "Release 1.21.0"
   git tag -a v1.21.0 -m "• 변경 사항 1
   • 변경 사항 2"
   git push && git push origin v1.21.0
   ```
   태그 메시지가 릴리스 노트가 되고, 앱 도움말 화면의 "변경 사항"에 표시됩니다.
   태그와 `versionName`이 다르거나, `versionName`이 주.부.수 형식이 아니면 빌드가 멈춥니다.

Actions 탭에서 Release 워크플로를 수동 실행하면 디버그 APK 빌드만 확인할 수 있습니다.
