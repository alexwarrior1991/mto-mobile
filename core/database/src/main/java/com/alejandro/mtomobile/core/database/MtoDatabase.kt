package com.alejandro.mtomobile.core.database

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.withTransaction
import com.alejandro.mtomobile.core.common.coroutines.Dispatcher
import com.alejandro.mtomobile.core.common.coroutines.MtoDispatcher
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Database(
    entities = [
        TeamEntity::class, ActivityEntity::class, WorkElementEntity::class, WireRunEntity::class,
        FleetVehicleEntity::class, TrackEntity::class, ExecutionPackageEntity::class,
        DailyReportEntity::class, ReportPersonEntity::class, ReportVehicleEntity::class,
        ReportEntryEntity::class, ReportMaterialEntity::class, SyncStateEntity::class, DataOwnerEntity::class,
        PendingOperationEntity::class, StockMaterialEntity::class, StockWarehouseEntity::class,
        TrackProgressEntity::class, TrackStripEntity::class,
        MaintenanceShiftEntity::class, MaintenanceTaskEntity::class, MaintenanceCheckItemEntity::class,
        MaintenanceTaskTypeEntity::class, MaintenanceOperationEntity::class,
        MaintenanceRecordEntity::class,
        MaintenanceTemplateItemEntity::class,
        FieldDeviceEntity::class, FieldSessionEntity::class, FieldCommandEntity::class, FieldEventEntity::class, FieldOutgoingEntity::class, InboxItemEntity::class,
        InfraItemEntity::class, InfraTrackStationEntity::class, GeoMapEntity::class, GeoMapProgressEntity::class,
    ],
    version = 11,
    // De la 2 a la 3 solo se añade (dos tablas y una columna): Room la escribe a partir de los dos esquemas.
    autoMigrations = [AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5),
        AutoMigration(from = 5, to = 6), AutoMigration(from = 6, to = 7), AutoMigration(from = 7, to = 8), AutoMigration(from = 8, to = 9), AutoMigration(from = 9, to = 10), AutoMigration(from = 10, to = 11)],
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class MtoDatabase : RoomDatabase() {
    abstract fun referenceDao(): ReferenceDao
    abstract fun reportDao(): ReportDao
    abstract fun syncStateDao(): SyncStateDao
    abstract fun outboxDao(): OutboxDao
    abstract fun stockDao(): StockDao
    abstract fun progressDao(): ProgressDao
    abstract fun maintenanceDao(): MaintenanceDao
    abstract fun maintenanceOutboxDao(): MaintenanceOutboxDao
    abstract fun fieldDao(): FieldDao
    abstract fun inboxDao(): InboxDao
    abstract fun infraDao(): InfraDao
    abstract fun geoMapDao(): GeoMapDao
}

/**
 * De quién son los datos del dispositivo. Un dispositivo es de una persona, pero si entra otra no puede
 * ver lo de la anterior: al cambiar el dueño se borra todo antes de traer lo suyo.
 */
@Singleton
class LocalDataOwner @Inject constructor(
    private val database: MtoDatabase,
    @param:Dispatcher(MtoDispatcher.IO) private val ioDispatcher: CoroutineDispatcher,
) {
    /** Deja la base a nombre de [userId]. Devuelve `true` si había datos de otra persona y se han borrado. */
    suspend fun claim(userId: String): Boolean {
        val previous = database.syncStateDao().owner()
        if (previous == userId) return false
        // `clearAllTables` bloquea: va al dispatcher de E/S.
        withContext(ioDispatcher) { database.clearAllTables() }
        database.withTransaction { database.syncStateDao().saveOwner(DataOwnerEntity(userId = userId)) }
        return previous != null
    }

    /** Al salir: nada de la persona se queda en el dispositivo. */
    suspend fun clear() = withContext(ioDispatcher) { database.clearAllTables() }
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): MtoDatabase =
        Room.databaseBuilder(context, MtoDatabase::class.java, "mto.db")
            // La versión 1 solo guardaba copias de lo que da el servicio: se puede tirar y volver a traer.
            // Desde la 2 hay trabajo sin sincronizar: un cambio de esquema lleva su migración, nunca esto.
            .fallbackToDestructiveMigrationFrom(dropAllTables = true, 1)
            .build()

    @Provides fun referenceDao(database: MtoDatabase): ReferenceDao = database.referenceDao()
    @Provides fun reportDao(database: MtoDatabase): ReportDao = database.reportDao()
    @Provides fun syncStateDao(database: MtoDatabase): SyncStateDao = database.syncStateDao()
    @Provides fun outboxDao(database: MtoDatabase): OutboxDao = database.outboxDao()
    @Provides fun stockDao(database: MtoDatabase): StockDao = database.stockDao()
    @Provides fun progressDao(database: MtoDatabase): ProgressDao = database.progressDao()
    @Provides fun maintenanceDao(database: MtoDatabase): MaintenanceDao = database.maintenanceDao()
    @Provides fun maintenanceOutboxDao(database: MtoDatabase): MaintenanceOutboxDao = database.maintenanceOutboxDao()
    @Provides fun fieldDao(database: MtoDatabase): FieldDao = database.fieldDao()
    @Provides fun inboxDao(database: MtoDatabase): InboxDao = database.inboxDao()
    @Provides fun infraDao(database: MtoDatabase): InfraDao = database.infraDao()
    @Provides fun geoMapDao(database: MtoDatabase): GeoMapDao = database.geoMapDao()
}
