package com.smartledger.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.smartledger.data.db.dao.BudgetDao
import com.smartledger.data.db.dao.CategoryDao
import com.smartledger.data.db.dao.ProjectDao
import com.smartledger.data.db.dao.RefundDao
import com.smartledger.data.db.dao.TransactionDao
import com.smartledger.data.db.entity.Budget
import com.smartledger.data.db.entity.Category
import com.smartledger.data.db.entity.CategoryBudget
import com.smartledger.data.db.entity.LedgerProject
import com.smartledger.data.db.entity.ProjectItem
import com.smartledger.data.db.entity.RefundRecord
import com.smartledger.data.db.entity.Transaction

@Database(
    entities = [
        Transaction::class,
        RefundRecord::class,
        Category::class,
        Budget::class,
        CategoryBudget::class,
        LedgerProject::class,
        ProjectItem::class,
    ],
    version = 4,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun refundDao(): RefundDao
    abstract fun transactionDao(): TransactionDao
    abstract fun categoryDao(): CategoryDao
    abstract fun budgetDao(): BudgetDao
    abstract fun projectDao(): ProjectDao

    companion object {
        private val newCategories = listOf(
            Category(name = "AI与软件订阅", icon = "AutoAwesome", color = 0xFF673AB7, type = "expense", sortOrder = 11, isDefault = true),
            Category(name = "赔付/运费险", icon = "VerifiedUser", color = 0xFF009688, type = "income", sortOrder = 5, isDefault = true),
        )

        private fun insertDefault(db: SupportSQLiteDatabase, category: Category) {
            db.execSQL(
                "INSERT INTO categories (name, icon, color, type, sortOrder, isDefault) " +
                    "SELECT ?, ?, ?, ?, ?, 1 WHERE NOT EXISTS " +
                    "(SELECT 1 FROM categories WHERE name = ? AND type = ?)",
                arrayOf(category.name, category.icon, category.color, category.type,
                    category.sortOrder, category.name, category.type)
            )
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN refundedAmount REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE transactions ADD COLUMN refundStatus TEXT NOT NULL DEFAULT 'none'")
                db.execSQL("ALTER TABLE transactions ADD COLUMN originalAmount REAL")
                db.execSQL("ALTER TABLE transactions ADD COLUMN currency TEXT NOT NULL DEFAULT 'CNY'")
                db.execSQL("ALTER TABLE transactions ADD COLUMN exchangeRate REAL NOT NULL DEFAULT 1.0")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS refund_records (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        originalTransactionId INTEGER, amount REAL NOT NULL,
                        originalAmount REAL, currency TEXT NOT NULL,
                        merchant TEXT, paymentMethod TEXT, channelHint TEXT, note TEXT,
                        refundTime INTEGER NOT NULL, status TEXT NOT NULL,
                        noticeKeys TEXT, createdAt INTEGER NOT NULL
                    )
                """.trimIndent())
                for (column in listOf("originalTransactionId", "refundTime", "status")) {
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_refund_records_$column ON refund_records ($column)")
                }
                newCategories.forEach { insertDefault(db, it) }
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "UPDATE categories SET sortOrder = 10 " +
                        "WHERE name = '其他' AND type = 'expense' AND sortOrder = 9"
                )
                db.execSQL(
                    "INSERT INTO categories (name, icon, color, type, sortOrder, isDefault) " +
                        "SELECT '信贷还款', 'CreditCard', 4284246976, 'expense', 9, 1 " +
                        "WHERE NOT EXISTS (" +
                        "SELECT 1 FROM categories WHERE name = '信贷还款' AND type = 'expense')"
                )
            }
        }

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `projects` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, " +
                        "`startTime` INTEGER NOT NULL, " +
                        "`endTime` INTEGER NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `project_items` (" +
                        "`projectId` INTEGER NOT NULL, " +
                        "`transactionId` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`projectId`, `transactionId`), " +
                        "FOREIGN KEY(`projectId`) REFERENCES `projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE, " +
                        "FOREIGN KEY(`transactionId`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_project_items_transactionId` ON `project_items` (`transactionId`)"
                )
            }
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "smart_ledger.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .addCallback(DatabaseCallback())
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }

    private class DatabaseCallback : Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) {
            super.onCreate(db)
            // 建库事务内完成初始化，首条通知也能查到分类。
            populateDefaultCategories(db)
        }

        private fun populateDefaultCategories(db: SupportSQLiteDatabase) {
            val defaultCategories = listOf(
                // 支出分类
                Category(name = "餐饮", icon = "Restaurant", color = 0xFFFF5722, type = "expense", sortOrder = 0, isDefault = true),
                Category(name = "交通", icon = "DirectionsCar", color = 0xFF2196F3, type = "expense", sortOrder = 1, isDefault = true),
                Category(name = "购物", icon = "ShoppingBag", color = 0xFFE91E63, type = "expense", sortOrder = 2, isDefault = true),
                Category(name = "娱乐", icon = "SportsEsports", color = 0xFF9C27B0, type = "expense", sortOrder = 3, isDefault = true),
                Category(name = "居住", icon = "Home", color = 0xFF795548, type = "expense", sortOrder = 4, isDefault = true),
                Category(name = "通讯", icon = "Phone", color = 0xFF00BCD4, type = "expense", sortOrder = 5, isDefault = true),
                Category(name = "医疗", icon = "LocalHospital", color = 0xFFF44336, type = "expense", sortOrder = 6, isDefault = true),
                Category(name = "教育", icon = "School", color = 0xFF3F51B5, type = "expense", sortOrder = 7, isDefault = true),
                Category(name = "日用", icon = "ShoppingCart", color = 0xFF4CAF50, type = "expense", sortOrder = 8, isDefault = true),
                Category(name = "信贷还款", icon = "CreditCard", color = 0xFF5C6BC0, type = "expense", sortOrder = 9, isDefault = true),
                Category(name = "其他", icon = "MoreHoriz", color = 0xFF607D8B, type = "expense", sortOrder = 10, isDefault = true),
                // 收入分类
                Category(name = "工资", icon = "Work", color = 0xFF4CAF50, type = "income", sortOrder = 0, isDefault = true),
                Category(name = "理财", icon = "TrendingUp", color = 0xFF00897B, type = "income", sortOrder = 1, isDefault = true),
                Category(name = "红包", icon = "CardGiftcard", color = 0xFFF44336, type = "income", sortOrder = 2, isDefault = true),
                Category(name = "转账", icon = "SwapHoriz", color = 0xFF2196F3, type = "income", sortOrder = 3, isDefault = true),
                Category(name = "其他", icon = "MoreHoriz", color = 0xFF607D8B, type = "income", sortOrder = 4, isDefault = true),
            )
            (defaultCategories + newCategories).forEach { insertDefault(db, it) }
        }
    }
}
