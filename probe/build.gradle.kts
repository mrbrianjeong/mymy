// CI 전용: 실제 유튜브에서 검색 → 오디오 URL 추출 → 다운로드가 되는지 확인하는 작은 JVM 프로그램
plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}
kotlin { jvmToolchain(17) }
dependencies {
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
application { mainClass.set("ProbeKt") }
