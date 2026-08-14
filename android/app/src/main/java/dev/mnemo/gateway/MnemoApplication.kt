package dev.mnemo.gateway

import android.app.Application
import androidx.room.Room
import dev.mnemo.gateway.data.AppDatabase
import dev.mnemo.gateway.data.GatewayPreferences
import dev.mnemo.gateway.data.SecretStore
import dev.mnemo.gateway.reminders.ReminderScheduler

class MnemoApplication : Application() {
    lateinit var database: AppDatabase
        private set
    lateinit var preferences: GatewayPreferences
        private set
    lateinit var secrets: SecretStore
        private set

    override fun onCreate() {
        super.onCreate()
        database = Room.databaseBuilder(this, AppDatabase::class.java, "mnemo-gateway.db")
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4,
            )
            .fallbackToDestructiveMigrationOnDowngrade()
            .build()
        preferences = GatewayPreferences(this)
        secrets = SecretStore(this)
        ReminderScheduler.schedule(this)
    }
}
