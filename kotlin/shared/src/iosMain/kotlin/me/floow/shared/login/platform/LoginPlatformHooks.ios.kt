package me.floow.shared.login.platform

import platform.Foundation.NSURL
import platform.UIKit.UIApplication

actual fun showToast(message: String) {
    println("Toast: $message")
}

actual fun openUrl(url: String) {
    val nsUrl = NSURL.URLWithString(url) ?: return
    UIApplication.sharedApplication.openURL(nsUrl)
}
