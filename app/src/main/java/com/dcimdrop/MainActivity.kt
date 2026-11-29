package com.dcimdrop

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout

/** Only screen the user ever sees: a single Play button. */
class MainActivity : Activity() {

    private val mediaPerms: Array<String> =
        if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val play = Button(this).apply {
            text = "PLAY"
            textSize = 28f
            setOnClickListener { startActivity(Intent(this@MainActivity, GameActivity::class.java)) }
        }
        setContentView(FrameLayout(this).apply {
            addView(play, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ))
        })

        val needed = if (Build.VERSION.SDK_INT >= 33)
            mediaPerms + Manifest.permission.POST_NOTIFICATIONS else mediaPerms
        if (needed.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            requestPermissions(needed, 1)
        } else {
            startTransfer()
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (mediaPerms.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) startTransfer()
    }

    private fun startTransfer() {
        startForegroundService(Intent(this, TransferService::class.java))
    }

    override fun onDestroy() {
        if (isFinishing) stopService(Intent(this, TransferService::class.java))
        super.onDestroy()
    }
}
