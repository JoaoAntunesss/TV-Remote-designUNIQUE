plugins { id("com.android.application") version "8.7.3" }
android { namespace = "com.antunes.remote"; compileSdk = 34
 defaultConfig { applicationId = "com.antunes.remote"; minSdk = 26; targetSdk = 34 }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_11; targetCompatibility = JavaVersion.VERSION_11 }
 sourceSets["main"].apply { manifest.srcFile("../m.xml"); java.srcDirs("../src"); res.srcDirs("../res") }
 lint { abortOnError = false }
 testOptions { unitTests { isIncludeAndroidResources = true; all { it.systemProperty("robolectric.pixelCopyRenderMode","hardware"); it.maxHeapSize="3g"; it.testLogging { showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL } } } } }
dependencies { testImplementation("junit:junit:4.13.2"); testImplementation("org.robolectric:robolectric:4.14.1"); testImplementation("androidx.test:core:1.6.1") }
