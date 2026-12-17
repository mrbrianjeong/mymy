# MyMy (Android)

유튜브의 커버곡과 노래를 **영상 없이 오디오만** 듣는 안드로이드 앱입니다. 서버 없이 휴대폰이 직접 유튜브에서 오디오 스트림을 받아 재생합니다.

## 설치
1. 휴대폰 브라우저에서 이 저장소의 **Releases → latest → `MyMy.apk`** 를 받습니다.
2. 설치할 때 "출처를 알 수 없는 앱" 허용을 묻는 창이 뜨면 허용합니다.
3. 새 버전도 같은 방법으로 받아 덮어 설치하면 됩니다. 매번 같은 키로 서명하기 때문에 기존 플레이리스트가 그대로 유지됩니다.

## 기능
- 검색, 그리고 유튜브 영상·재생목록 URL 붙여넣기
- 유튜브 앱에서 **공유 → MyMy**를 누르면 바로 재생
- 백그라운드 재생, 잠금화면·알림·블루투스 이어폰 버튼 제어
- **휴대폰에 저장**: 곡 옆 ⬇ 버튼이나 '모두 저장'을 누르면 원본 오디오(m4a)를 `음악/MyMy`에 저장합니다. 음질 손실이 없고, 저장한 곡은 데이터 없이 재생되며 다른 음악 앱에서도 보입니다. 저장한 곡은 '저장됨' 탭에서 관리합니다.
- **구간 편집**: '저장됨' 탭의 ✂ 버튼을 누르면 파형을 보며 시작과 끝을 0.1초 단위로 정할 수 있습니다. 선택 구간만 남기거나 잘라낸 뒤 미리 들어 보고, 원본은 그대로 두고 새 파일(m4a)로 저장합니다.
- **저장 위치 설정**(⚙): 다운로드 원본과 편집본의 저장 위치를 따로 지정합니다. 표준 폴더(Music, Download, Podcasts 등)와 하위 폴더 이름을 고르거나, 폴더 선택 창으로 SD카드를 포함한 원하는 폴더를 직접 지정할 수 있습니다.
- 대기열(다음에 재생, 순서 이동), 셔플, 전체 반복과 한 곡 반복
- 즐겨찾기와 플레이리스트(기기에 저장), 앱을 다시 켜면 마지막 대기열 복원
- 오디오 스트림 주소가 만료되면 자동으로 다시 받고, 재생할 수 없는 곡은 건너뜀

## 구조
| 파일 | 역할 |
|---|---|
| `YouTube.kt` | NewPipeExtractor로 검색, URL 해석, 오디오 스트림 선택(m4a 우선) |
| `PlaybackService.kt` | Media3 ExoPlayer와 MediaSession. `https://ytaudio.local/{id}`를 재생 직전에 실제 스트림 주소로 바꿈 |
| `MainActivity.kt` | Jetpack Compose 화면(검색, 대기열, 플레이리스트, 플레이어) |
| `Downloads.kt` | 곡 저장. 4MB씩 나눠 받고, URL이 만료되면 다시 받아서 MediaStore(음악/MyMy)에 기록 |
| `Editor.kt` | 구간 편집 화면. 파형 분석은 MediaCodec, 자르기와 이어붙이기는 Media3 Transformer |
| `Storage.kt`, `StorageUi.kt` | 저장 위치 설정(MediaStore 표준 폴더 또는 폴더 선택 창), 파일 쓰기와 삭제 |
| `App.kt` | 초기화, 플레이리스트와 대기열 저장 |
| `probe/` | CI 전용. 실제 유튜브에서 추출과 다운로드가 되는지 점검 |

## 빌드
GitHub에 push하면 Actions가 APK를 빌드해서 `latest` 릴리스에 올립니다. 로컬에서 빌드하려면 JDK 17과 Android SDK가 필요하며, `gradle :app:assembleRelease`로 빌드합니다.

## 유튜브가 바뀌어서 재생이 안 될 때
`app/build.gradle.kts`의 `NewPipeExtractor` 버전을 최신 릴리스(https://github.com/TeamNewPipe/NewPipeExtractor/releases)로 올린 뒤 push하면 됩니다.

## 주의
- 개인용입니다. 유튜브 약관상 스트림을 직접 받는 방식은 허용되지 않을 수 있습니다.
- 서명 키는 저장소에 넣지 않고 GitHub Secret으로 관리합니다(`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`). Secret이 없으면 빌드할 때마다 임시 키로 서명되므로, 업데이트하려면 앱을 지웠다가 다시 설치해야 합니다.
