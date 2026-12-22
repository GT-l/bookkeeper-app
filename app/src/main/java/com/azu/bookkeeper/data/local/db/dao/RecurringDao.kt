package com.azu.bookkeeper.data.local.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.azu.bookkeeper.data.local.db.entity.RecurringOccurrenceEntity
import com.azu.bookkeeper.data.local.db.entity.RecurringTemplateEntity

@Dao
interface RecurringDao {

    @Query("SELECT * FROM recurring_templates ORDER BY template_id ASC")
    suspend fun getAllTemplates(): List<RecurringTemplateEntity>

    @Query("SELECT * FROM recurring_templates WHERE template_id = :templateId")
    suspend fun findTemplateById(templateId: Long): RecurringTemplateEntity?

    @Query("SELECT * FROM recurring_templates WHERE anchor_bill_id = :billId LIMIT 1")
    suspend fun findTemplateByAnchorBillId(billId: Long): RecurringTemplateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTemplate(template: RecurringTemplateEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTemplates(templates: List<RecurringTemplateEntity>): List<Long>

    @Update
    suspend fun updateTemplate(template: RecurringTemplateEntity)

    @Query("UPDATE recurring_templates SET last_error = :error WHERE template_id = :templateId")
    suspend fun updateLastError(templateId: Long, error: String)

    @Query("DELETE FROM recurring_templates WHERE template_id = :templateId")
    suspend fun deleteTemplate(templateId: Long)

    @Query("DELETE FROM recurring_templates")
    suspend fun deleteAllTemplates()

    @Query("SELECT * FROM recurring_occurrences ORDER BY occurrence_id ASC")
    suspend fun getAllOccurrences(): List<RecurringOccurrenceEntity>

    @Query("SELECT * FROM recurring_occurrences WHERE template_id = :templateId AND occurrence_date = :date LIMIT 1")
    suspend fun findOccurrence(templateId: Long, date: String): RecurringOccurrenceEntity?

    /** 唯一索引冲突时返回 -1（OnConflictStrategy.IGNORE），调用方据此回滚整个入账事务。 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOccurrence(occurrence: RecurringOccurrenceEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOccurrences(occurrences: List<RecurringOccurrenceEntity>): List<Long>

    @Query("DELETE FROM recurring_occurrences WHERE template_id = :templateId")
    suspend fun deleteOccurrencesByTemplate(templateId: Long)

    @Query("DELETE FROM recurring_occurrences WHERE bill_id = :billId")
    suspend fun deleteOccurrencesByBillId(billId: Long)

    @Query("DELETE FROM recurring_occurrences")
    suspend fun deleteAllOccurrences()
}
