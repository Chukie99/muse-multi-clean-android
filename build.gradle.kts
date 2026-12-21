plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
}

// Clean build environment: worker-daemon sockets are unavailable, compile in-process.
allprojects {
    tasks.withType<JavaCompile>().configureEach {
        options.isFork = false
    }
}
