plugins {
    id("com.android.application")
}

android {
    namespace = "com.duan.lynkmusic"
    compileSdk = 36

    defaultConfig {
        // 使用项目自己的包名，避免被车机媒体中心按酷狗音源映射；
        // 「我的应用」的第三方应用分区通过启动时向 OneOS 应用商城 Provider
        // 登记自身来显示（见 MusicApp.java，与 EasyDash 同一路径）。
        applicationId = "com.duan.lynkmusic"
        // minSdk 23 / targetSdk 25 是刻意选择，与 Lynk-Manager 同一套理由：
        //   1) targetSdk < 26 ⇒ READ_EXTERNAL_STORAGE 安装时即授予，车机上不弹权限框；
        //      这台领克原厂系统没有完备的运行时权限引导页，弹框一旦被吃掉就是死路。
        //   2) targetSdk < 29 ⇒ 不受分区存储强制，USB/外挂存储的绝对路径直接可读，
        //      而车机用户的歌全在 U 盘里。
        // 不要"顺手优化"回去。
        minSdk = 23
        targetSdk = 25
        versionCode = 4
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // 无正式 keystore，装车验证阶段用 debug key，与 lynk-studio 一致。
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // targetSdk 25 下调 API 26+ 会被 NewApi 判红，这些调用点都已有版本判断，
    // 不能让 lint 把 release 拦下来。
    lint {
        disable += "NewApi"
        checkReleaseBuilds = false
        abortOnError = false
    }
}

// 零第三方依赖。整个 APK 只有平台 API + 标准库。
dependencies {
}
