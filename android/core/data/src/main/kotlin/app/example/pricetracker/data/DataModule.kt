package app.example.pricetracker.data

import android.content.Context
import androidx.room.Room
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.repo.SystemTimeSource
import app.example.pricetracker.data.repo.TimeSource
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DataModule {
    @Provides @Singleton
    fun database(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.NAME)
            .addMigrations(*AppDatabase.MIGRATIONS)
            .addCallback(AppDatabase.CALLBACK)
            .build()

    @Provides fun products(db: AppDatabase) = db.products()
    @Provides fun stores(db: AppDatabase) = db.stores()
    @Provides fun prices(db: AppDatabase) = db.prices()
    @Provides fun lists(db: AppDatabase) = db.lists()
    @Provides fun purchases(db: AppDatabase) = db.purchases()
    @Provides fun aliases(db: AppDatabase) = db.aliases()
    @Provides fun parsers(db: AppDatabase) = db.parsers()
    @Provides fun productLinks(db: AppDatabase) = db.productLinks()
    @Provides fun sync(db: AppDatabase) = db.sync()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class TimeModule {
    @Binds abstract fun time(impl: SystemTimeSource): TimeSource
}
