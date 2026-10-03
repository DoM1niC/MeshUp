package eu.threedns.meshup.data.db

import android.content.Context
import androidx.room3.AutoMigration
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.AndroidSQLiteDriver

/** Aktuelle Schemaversion – auch für die Kontoübertragung (neuere Backups ablehnen). */
const val DB_VERSION = 11

@Database(
    entities = [
        ContactEntity::class,
        ConversationEntity::class,
        GroupMemberEntity::class,
        MessageEntity::class,
        ReceiptEntity::class,
        EnvelopeEntity::class,
        TombstoneEntity::class,
        CallEntity::class,
        GroupBanEntity::class,
        IdentityEntity::class,
        FileEntity::class,
        ReactionEntity::class,
        PollEntity::class,
        PollVoteEntity::class,
        StoryEntity::class,
        StoryViewEntity::class,
        PinEntity::class,
        ScheduledMessageEntity::class,
        SosAlertEntity::class,
        SosResponseEntity::class,
    ],
    version = DB_VERSION,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6), AutoMigration(from = 6, to = 7), AutoMigration(from = 7, to = 8), AutoMigration(from = 8, to = 9), AutoMigration(from = 9, to = 10), AutoMigration(from = 10, to = 11)],
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun contacts(): ContactDao
    abstract fun conversations(): ConversationDao
    abstract fun groups(): GroupDao
    abstract fun messages(): MessageDao
    abstract fun receipts(): ReceiptDao
    abstract fun envelopes(): EnvelopeDao
    abstract fun tombstones(): TombstoneDao
    abstract fun calls(): CallDao
    abstract fun identities(): IdentityDao
    abstract fun files(): FileDao
    abstract fun reactions(): ReactionDao
    abstract fun polls(): PollDao
    abstract fun stories(): StoryDao
    abstract fun pins(): PinDao
    abstract fun scheduled(): ScheduledDao
    abstract fun sos(): SosDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "meshup.db")
                .setDriver(AndroidSQLiteDriver())
                .build()
    }
}
