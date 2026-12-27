package com.nuvio.app.core.build

internal val appUserAgent: String
    get() = "NuvioDesktop/${AppVersionPolicy.displayVersionName.ifBlank { "dev" }}"
