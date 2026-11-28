package app.pumping.data

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import app.pumping.domain.Volume
import kotlinx.coroutines.flow.Flow

/** Intake is independent of pumping output and stock removed from a bag. */
enum class FeedingSource(val label: String) {
    UNKNOWN("Not specified"), BREAST_MILK("Breast milk"), FORMULA("Formula"), MIXED("Breast milk + Formula")
}

@Entity(tableName = "formula_profiles", indices = [Index("archived")])
data class FormulaProfile(
    @PrimaryKey val id: String = newId(),
    val name: String,
    val brand: String = "",
    val variant: String = "",
    val notes: String = "",
    val archived: Boolean = false,
    val created: Long = System.currentTimeMillis(),
    val updated: Long = created,
    val revision: Long = 1,
)

@Entity(tableName = "feedings", indices = [Index("start"), Index("source"), Index("formulaProfileId")], foreignKeys = [
    ForeignKey(entity = FormulaProfile::class, parentColumns = ["id"], childColumns = ["formulaProfileId"], onDelete = ForeignKey.SET_NULL)
])
data class Feeding(
    @PrimaryKey val id: String = newId(),
    val start: Long,
    val end: Long? = null,
    val total: Long,
    val source: FeedingSource = FeedingSource.UNKNOWN,
    val breastMilk: Long? = null,
    val formula: Long? = null,
    val formulaProfileId: String? = null,
    val formulaName: String = "",
    val notes: String = "",
    val created: Long = System.currentTimeMillis(),
    val updated: Long = created,
    val revision: Long = 1,
    @ColumnInfo(defaultValue = "0") val breastfeeding: Boolean = false,
    @ColumnInfo(defaultValue = "NULL") val breastfeedingVolume: Long? = null,
)

/** Immutable stock operation + snapshots survive bag/profile/feeding deletion. No implicit refunds. */
@Entity(tableName = "feeding_withdrawals", indices = [Index("feedingId"), Index("feedingRecordId"), Index("bagId"),
    Index(value = ["movementId"], unique = true), Index(value = ["movementRecordId"], unique = true), Index(value = ["reversalMovementId"], unique = true), Index(value = ["reversalRecordId"], unique = true)], foreignKeys = [
    ForeignKey(entity = Feeding::class, parentColumns = ["id"], childColumns = ["feedingId"], onDelete = ForeignKey.SET_NULL),
    ForeignKey(entity = Bag::class, parentColumns = ["id"], childColumns = ["bagId"], onDelete = ForeignKey.SET_NULL),
    ForeignKey(entity = Movement::class, parentColumns = ["id"], childColumns = ["movementId"], onDelete = ForeignKey.SET_NULL),
    ForeignKey(entity = Movement::class, parentColumns = ["id"], childColumns = ["reversalMovementId"], onDelete = ForeignKey.SET_NULL),
])
data class FeedingWithdrawal(
    @PrimaryKey val id: String = newId(),
    val feedingId: String?,
    val feedingRecordId: String,
    val feedingStart: Long,
    val bagId: String?,
    val bagRecordId: String,
    val bagNumber: Int,
    val amount: Long,
    val time: Long,
    val movementId: String?,
    val movementRecordId: String,
    val reversedAt: Long? = null,
    val reversalMovementId: String? = null,
    val reversalRecordId: String? = null,
    val created: Long = System.currentTimeMillis(),
    val updated: Long = created,
    val revision: Long = 1,
)

data class FeedingWithdrawalRequest(val id: String = newId(), val bagId: String, val amount: Long)

fun validateFormulaProfile(p: FormulaProfile) {
    require(p.id.isNotBlank() && p.id.length <= 512 && p.name.isNotBlank() && p.name == p.name.trim() && p.name.length <= 120) { "Enter a formula name of up to 120 characters" }
    require(p.brand.length <= 120 && p.variant.length <= 120 && p.notes.length <= 10000) { "Formula details are too long" }
    require(p.created >= 0 && p.updated >= p.created && p.revision > 0) { "Invalid formula metadata" }
}

fun validateFeeding(f: Feeding) {
    require(f.id.isNotBlank() && f.id.length <= 512) { "Invalid feeding ID" }
    require(f.start in 0..253402300799999L && (f.end == null || f.end in f.start..253402300799999L)) { "End must not precede the feeding start" }
    require(f.total in 0..Volume.MAX && listOfNotNull(f.breastMilk, f.formula).all { it in 0..f.total }) { "Invalid consumed quantity" }
    if (f.breastMilk != null && f.formula != null) require(f.breastMilk + f.formula == f.total) { "Breast milk and formula must add up to total consumed" }
    when (f.source) {
        FeedingSource.UNKNOWN -> require(f.breastMilk == null && f.formula == null) { "Unspecified source must not attribute milk to a component" }
        FeedingSource.BREAST_MILK -> require((f.breastMilk == null || f.breastMilk == f.total) && (f.formula == null || f.formula == 0L)) { "Breast-milk feeding has inconsistent components" }
        FeedingSource.FORMULA -> require((f.formula == null || f.formula == f.total) && (f.breastMilk == null || f.breastMilk == 0L)) { "Formula feeding has inconsistent components" }
        FeedingSource.MIXED -> require((f.breastMilk ?: 0) > 0 && (f.formula ?: 0) > 0 && f.breastMilk!! + f.formula!! == f.total) { "Mixed feeding needs positive breast milk and formula amounts that sum to total" }
    }
    require((f.source in listOf(FeedingSource.FORMULA, FeedingSource.MIXED)) || (f.formulaProfileId == null && f.formulaName.isEmpty())) { "Formula details require a formula source" }
    require(f.breastfeedingVolume == null || (f.breastfeeding && f.breastfeedingVolume in 0..Volume.MAX)) { "Measured breastfeeding requires Breastfeeding" }
    require(!f.breastfeeding || f.source != FeedingSource.UNKNOWN || f.total == 0L) { "Breastfeeding-only records have no bottle intake" }
    require(!f.breastfeeding || f.source == FeedingSource.UNKNOWN || f.total > 0) { "Bottle intake must be positive when breastfeeding is also recorded" }
    require(f.formulaName.length <= 120 && f.notes.length <= 10000) { "Feeding notes or label are too long" }
    require(f.created >= 0 && f.updated >= f.created && f.revision > 0) { "Invalid feeding metadata" }
}

@Dao
interface FeedingDao {
    @Query("SELECT * FROM feedings ORDER BY start DESC, id") fun feedings(): Flow<List<Feeding>>
    @Query("SELECT * FROM feedings ORDER BY start DESC, id") suspend fun allFeedings(): List<Feeding>
    @Query("SELECT * FROM feedings WHERE id = :id") suspend fun feeding(id: String): Feeding?
    @Insert suspend fun insertFeeding(f: Feeding)
    @Update suspend fun updateFeeding(f: Feeding)
    @Query("DELETE FROM feedings WHERE id = :id") suspend fun deleteFeeding(id: String)
    @Query("DELETE FROM feedings") suspend fun clearFeedings()
    @Query("SELECT * FROM formula_profiles ORDER BY archived, name COLLATE NOCASE, id") fun formulas(): Flow<List<FormulaProfile>>
    @Query("SELECT * FROM formula_profiles ORDER BY archived, name COLLATE NOCASE, id") suspend fun allFormulas(): List<FormulaProfile>
    @Query("SELECT * FROM formula_profiles WHERE id = :id") suspend fun formula(id: String): FormulaProfile?
    @Insert suspend fun insertFormula(p: FormulaProfile)
    @Update suspend fun updateFormula(p: FormulaProfile)
    @Query("DELETE FROM formula_profiles WHERE id = :id") suspend fun deleteFormula(id: String)
    @Query("DELETE FROM formula_profiles") suspend fun clearFormulas()
    @Query("SELECT * FROM feeding_withdrawals ORDER BY time, id") fun withdrawals(): Flow<List<FeedingWithdrawal>>
    @Query("SELECT * FROM feeding_withdrawals ORDER BY time, id") suspend fun allWithdrawals(): List<FeedingWithdrawal>
    @Query("SELECT * FROM feeding_withdrawals WHERE id = :id") suspend fun withdrawal(id: String): FeedingWithdrawal?
    @Insert suspend fun insertWithdrawal(w: FeedingWithdrawal)
    @Update suspend fun updateWithdrawal(w: FeedingWithdrawal)
    @Query("DELETE FROM feeding_withdrawals") suspend fun clearWithdrawals()
}

val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS formula_profiles (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, brand TEXT NOT NULL, variant TEXT NOT NULL, notes TEXT NOT NULL, archived INTEGER NOT NULL, created INTEGER NOT NULL, updated INTEGER NOT NULL, revision INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_formula_profiles_archived ON formula_profiles(archived)")
        db.execSQL("CREATE TABLE IF NOT EXISTS feedings (id TEXT NOT NULL PRIMARY KEY, start INTEGER NOT NULL, end INTEGER, total INTEGER NOT NULL, source TEXT NOT NULL, breastMilk INTEGER, formula INTEGER, formulaProfileId TEXT, formulaName TEXT NOT NULL, notes TEXT NOT NULL, created INTEGER NOT NULL, updated INTEGER NOT NULL, revision INTEGER NOT NULL, FOREIGN KEY(formulaProfileId) REFERENCES formula_profiles(id) ON UPDATE NO ACTION ON DELETE SET NULL)")
        for (field in listOf("start", "source", "formulaProfileId")) db.execSQL("CREATE INDEX IF NOT EXISTS index_feedings_$field ON feedings($field)")
        db.execSQL("CREATE TABLE IF NOT EXISTS feeding_withdrawals (id TEXT NOT NULL PRIMARY KEY, feedingId TEXT, feedingRecordId TEXT NOT NULL, feedingStart INTEGER NOT NULL, bagId TEXT, bagRecordId TEXT NOT NULL, bagNumber INTEGER NOT NULL, amount INTEGER NOT NULL, time INTEGER NOT NULL, movementId TEXT, movementRecordId TEXT NOT NULL, reversedAt INTEGER, reversalMovementId TEXT, reversalRecordId TEXT, created INTEGER NOT NULL, updated INTEGER NOT NULL, revision INTEGER NOT NULL, FOREIGN KEY(feedingId) REFERENCES feedings(id) ON UPDATE NO ACTION ON DELETE SET NULL, FOREIGN KEY(bagId) REFERENCES bags(id) ON UPDATE NO ACTION ON DELETE SET NULL, FOREIGN KEY(movementId) REFERENCES movements(id) ON UPDATE NO ACTION ON DELETE SET NULL, FOREIGN KEY(reversalMovementId) REFERENCES movements(id) ON UPDATE NO ACTION ON DELETE SET NULL)")
        for (field in listOf("feedingId", "feedingRecordId", "bagId", "reversalMovementId", "movementId", "movementRecordId", "reversalRecordId")) {
            val unique = if (field in listOf("movementId", "movementRecordId", "reversalMovementId", "reversalRecordId")) "UNIQUE " else ""
            db.execSQL("CREATE ${unique}INDEX IF NOT EXISTS index_feeding_withdrawals_$field ON feeding_withdrawals($field)")
        }
    }
}


/** Additive: old source and measured bottle quantities are never reclassified as nursing. */
val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE feedings ADD COLUMN breastfeeding INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE feedings ADD COLUMN breastfeedingVolume INTEGER DEFAULT NULL")
    }
}
