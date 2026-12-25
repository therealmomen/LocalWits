package com.localmind.app

import kotlin.concurrent.thread
import com.localmind.app.search.SearchModel
import com.localmind.engine.Smoothness
import com.localmind.data.settings.SettingsRepository
import com.localmind.skills.PageNetwork
import com.localmind.app.privacy.OldChats
import java.io.File
import com.localmind.app.problems.Problems
import android.app.Application
import com.localmind.app.chat.AttachmentStore
import com.localmind.app.di.AppScope
import com.localmind.app.goal.Goals
import com.localmind.data.agent.GoalDao
import com.localmind.data.chat.ChatRepository
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class LocalMindApplication : Application() {
    @Inject lateinit var attachments: AttachmentStore
    @Inject lateinit var createdFiles: com.localmind.app.files.CreatedFiles
    @Inject lateinit var chats: ChatRepository
    @Inject lateinit var goals: Goals
    @Inject lateinit var goalDao: GoalDao
    @Inject lateinit var settings: SettingsRepository

    @Inject lateinit var library: com.localmind.app.model.ModelLibrary
    @Inject lateinit var oldChats: OldChats
    @Inject lateinit var searchModel: SearchModel
    @Inject @AppScope lateinit var scope: CoroutineScope

    override fun onCreate() {
        Problems.start(File(filesDir, "problems.json")) // before anything can go wrong
        super.onCreate()
        attachments.cleanUp()
        thread { createdFiles.cleanUp() }
        searchModel.start()
        scope.launch { library.removeServices() }
        scope.launch { settings.options.collect {
            PageNetwork.allowed = !it.privacy.localOnly
            Smoothness.wanted = it.smoothScreen
        } }
        scope.launch {
            chats.deletePrivate()
            oldChats.delete()
            goalDao.resumeInterrupted()
            goals.schedule()
        }
    }
}
