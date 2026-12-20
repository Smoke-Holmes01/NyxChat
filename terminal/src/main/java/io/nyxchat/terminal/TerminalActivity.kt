package io.nyxchat.terminal

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast

// A foreground entry point also lets devices with background launch restrictions
// activate the companion before NyxChat binds the signature-protected service.
class TerminalActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val host = "io.nyxchat.android"
        if (packageManager.checkSignatures(packageName, host) != PackageManager.SIGNATURE_MATCH) {
            Toast.makeText(this, "请先安装配套的 NyxChat", Toast.LENGTH_LONG).show()
        } else if (callingPackage == host) {
            setResult(RESULT_OK)
        } else {
            startActivity(Intent("io.nyxchat.android.OPEN_TERMINAL")
                .setClassName(host, "$host.MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }
}
