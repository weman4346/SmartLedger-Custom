package com.smartledger.ui.record

import android.app.Application
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.smartledger.SmartLedgerApp
import com.smartledger.data.db.entity.Category
import com.smartledger.data.db.entity.Transaction
import com.smartledger.service.SmartCategorizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A second tap while Room is writing the same form must not enqueue another insert. */
internal class RecordSaveGate {
    private val saving = Mutex()

    suspend fun submit(amount: Double, write: suspend () -> Unit) {
        if (!amount.isFinite() || amount <= 0.0 || !saving.tryLock()) return
        try {
            write()
        } finally {
            saving.unlock()
        }
    }
}

class RecordViewModel(application: Application) : AndroidViewModel(application) {

    private val gate = RecordSaveGate()
    private val transactionRepo = (application as SmartLedgerApp).transactionRepository
    private val categoryRepo = (application as SmartLedgerApp).categoryRepository

    fun getCategories(type: String): Flow<List<Category>> = categoryRepo.getByType(type)

    fun saveTransaction(
        amount: Double,
        type: String,
        category: Category?,
        merchant: String?,
        paymentMethod: String?,
        note: String?,
        onSuccess: () -> Unit
    ) {
        viewModelScope.launch {
            gate.submit(amount) {
                val transaction = Transaction(
                    amount = amount, type = type, categoryId = category?.id,
                    merchant = merchant, paymentMethod = paymentMethod, note = note,
                    source = "manual", transactionTime = System.currentTimeMillis()
                )
                try {
                    transactionRepo.insert(transaction)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Toast.makeText(getApplication(), "保存失败，请核对分类后重试", Toast.LENGTH_SHORT).show()
                    return@submit
                }
                if (category != null) {
                    withContext(Dispatchers.IO) {
                        SmartCategorizer.saveMerchantCategory(getApplication(), merchant.orEmpty(), category.id, category.name)
                    }
                }
                onSuccess()
            }
        }
    }
}
