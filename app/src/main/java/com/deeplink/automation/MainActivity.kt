package com.deeplink.automation

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var queries: EditText
    private lateinit var phraseCount: EditText
    private lateinit var typeMin: EditText
    private lateinit var typeMax: EditText
    private lateinit var betweenMin: EditText
    private lateinit var betweenMax: EditText
    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val prefs = getSharedPreferences("config", MODE_PRIVATE)

        queries = findViewById(R.id.queries)
        phraseCount = findViewById(R.id.phraseCount)
        typeMin = findViewById(R.id.typeMin)
        typeMax = findViewById(R.id.typeMax)
        betweenMin = findViewById(R.id.betweenMin)
        betweenMax = findViewById(R.id.betweenMax)
        statusText = findViewById(R.id.statusText)

        queries.setText(prefs.getString("queries", DEFAULT_QUERIES))
        phraseCount.setText(prefs.getInt("phraseCount", 10).toString())
        typeMin.setText(prefs.getInt("typeMin", 60).toString())
        typeMax.setText(prefs.getInt("typeMax", 180).toString())
        betweenMin.setText(prefs.getInt("betweenMin", 4000).toString())
        betweenMax.setText(prefs.getInt("betweenMax", 9000).toString())

        findViewById<Button>(R.id.generatePhrases).setOnClickListener {
            val n = phraseCount.text.toString().toIntOrNull() ?: 10
            if (n !in 1..PhraseGenerator.MAX_COUNT) {
                showAppToast(
                    "Count must be between 1 and ${PhraseGenerator.MAX_COUNT}",
                    Toast.LENGTH_SHORT
                )
                return@setOnClickListener
            }
            val phrases = PhraseGenerator.generate(n)
            queries.setText(phrases.joinToString("\n"))
            saveConfig()
            showAppToast("Generated ${phrases.size} phrases", Toast.LENGTH_SHORT)
        }

        findViewById<Button>(R.id.openSettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.showOverlay).setOnClickListener {
            saveConfig()
            if (!isServiceEnabled()) {
                showAppToast("Enable DeepLink in Accessibility settings first")
                return@setOnClickListener
            }
            startService(Intent(this, AutoSearchService::class.java).apply {
                action = AutoSearchService.ACTION_SHOW_OVERLAY
            })
        }

        findViewById<Button>(R.id.hideOverlay).setOnClickListener {
            startService(Intent(this, AutoSearchService::class.java).apply {
                action = AutoSearchService.ACTION_HIDE_OVERLAY
            })
        }
    }

    override fun onResume() {
        super.onResume()
        val enabled = isServiceEnabled()
        statusText.text =
            if (enabled) "SERVICE ONLINE" else "SERVICE OFFLINE — ENABLE BELOW"
        statusText.setTextColor(getColor(if (enabled) R.color.ok else R.color.warn))
    }

    private fun saveConfig() {
        val tMin = typeMin.text.toString().toIntOrNull() ?: 60
        val tMax = typeMax.text.toString().toIntOrNull() ?: 180
        val bMin = betweenMin.text.toString().toIntOrNull() ?: 4000
        val bMax = betweenMax.text.toString().toIntOrNull() ?: 9000

        if (queries.text.lineSequence().map { it.trim() }.none { it.isNotEmpty() }) {
            showAppToast("Add at least one query", Toast.LENGTH_SHORT)
            return
        }

        getSharedPreferences("config", MODE_PRIVATE).edit()
            .putString("queries", queries.text.toString())
            .putInt("phraseCount", phraseCount.text.toString().toIntOrNull() ?: 10)
            .putInt("typeMin", tMin)
            .putInt("typeMax", tMax)
            .putInt("betweenMin", bMin)
            .putInt("betweenMax", bMax)
            .apply()
    }

    private fun isServiceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.split(':').any { it.contains("com.deeplink.automation") }
    }

    companion object {
        private const val DEFAULT_QUERIES =
            "rust android tutorial\naccessibility service kotlin\nuniffi bindgen example"
    }
}