package com.neptype.voice

import android.app.Application
import android.content.ComponentCallbacks2
import com.neptype.voice.data.AutoVocabularyLearner
import com.neptype.voice.data.DictionaryRepository
import com.neptype.voice.data.HistoryRepository
import com.neptype.voice.data.SettingsRepository
import com.neptype.voice.engine.EngineManager

class NepTypeApplication : Application() {

    lateinit var settingsRepository: SettingsRepository
        private set

    lateinit var historyRepository: HistoryRepository
        private set

    lateinit var dictionaryRepository: DictionaryRepository
        private set

    lateinit var autoVocabularyLearner: AutoVocabularyLearner
        private set

    lateinit var engineManager: EngineManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settingsRepository = SettingsRepository(this)
        historyRepository = HistoryRepository(this)
        dictionaryRepository = DictionaryRepository(this)
        autoVocabularyLearner = AutoVocabularyLearner(this, dictionaryRepository)
        engineManager = EngineManager(this, settingsRepository, dictionaryRepository)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            engineManager.onLowMemory()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        engineManager.onLowMemory()
    }

    companion object {
        lateinit var instance: NepTypeApplication
            private set
    }
}
