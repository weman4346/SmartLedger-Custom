package com.smartledger.ui.home

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.smartledger.SmartLedgerApp
import com.smartledger.data.db.dao.LedgerTotals
import com.smartledger.data.db.entity.Category
import com.smartledger.data.db.entity.Transaction
import com.smartledger.service.SmartCategorizer
import com.smartledger.service.RefundReconciler
import com.smartledger.data.db.entity.RefundRecord
import kotlinx.coroutines.flow.map
import com.smartledger.util.DateUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun decodeInitialBalance(value: Any?): Double = when (value) {
    is String -> value.toDoubleOrNull()
    is Number -> value.toDouble()
    else -> null
}?.takeIf { it.isFinite() } ?: 0.0

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class HomeViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val PREFS = "smart_ledger"
        private const val KEY_INITIAL_BALANCE = "initial_balance"
        /** 合并短时间多次 Room 失效，减轻记账后首页卡顿 */
        private const val UI_DEBOUNCE_MS = 120L
    }

    private val repo = (application as SmartLedgerApp).transactionRepository
    private val categoryRepo = (application as SmartLedgerApp).categoryRepository
    private val prefs by lazy {
        application.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** 跨日打开仍刷新「今日」区间 */
    // A same-day tab return must not cancel and recreate three live Room queries.
    private val dateTick = MutableStateFlow(DateUtil.getTodayStartTime())
    val today = dateTick.asStateFlow()

    /** 当前查看的月份 yyyy-MM，可切换历史 */
    private val _selectedYearMonth = MutableStateFlow(DateUtil.getCurrentYearMonth())
    val selectedYearMonth: StateFlow<String> = _selectedYearMonth.asStateFlow()

    /** 期初余额：用户设定的起始资产，总余额 = 期初 + 全部收入 - 全部支出 */
    private val _initialBalance = MutableStateFlow(0.0)
    val initialBalance: StateFlow<Double> = _initialBalance.asStateFlow()
    private val balanceLoad = viewModelScope.launch {
        _initialBalance.value = withContext(Dispatchers.IO) {
            decodeInitialBalance(prefs.all[KEY_INITIAL_BALANCE])
        }
    }

    private val totals = repo.totals()
        .debounce(UI_DEBOUNCE_MS)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LedgerTotals())

    val totalIncome = totals.map { it.income }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), 0.0)

    val totalExpense = totals.map { it.expense }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), 0.0)

    val totalBalance: StateFlow<Double> = combine(_initialBalance, totals) { initial, sums ->
        initial + sums.income - sums.expense
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), _initialBalance.value)

    val todayExpense: StateFlow<Double> = dateTick.flatMapLatest { start ->
        repo.getExpenseSum(start, DateUtil.getTodayEndTime())
    }
        .debounce(UI_DEBOUNCE_MS)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0.0)

    private val monthTotals = combine(dateTick, _selectedYearMonth) { _, ym -> ym }
        .flatMapLatest { ym -> repo.totals(DateUtil.getMonthStartTime(ym), DateUtil.getMonthEndTime(ym)) }
        .debounce(UI_DEBOUNCE_MS)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LedgerTotals())

    val monthExpense = monthTotals.map { it.expense }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), 0.0)

    val monthIncome = monthTotals.map { it.income }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), 0.0)

    val recentTransactions: StateFlow<List<Transaction>> =
        combine(dateTick, _selectedYearMonth) { _, ym -> ym }
            .flatMapLatest { ym ->
                repo.getByTimeRange(DateUtil.getMonthStartTime(ym), DateUtil.getMonthEndTime(ym))
            }
            .debounce(UI_DEBOUNCE_MS)
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val db = (application as SmartLedgerApp).database

    val pendingRefunds: StateFlow<List<RefundRecord>> = repo.refundDao.getPending()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val monthRefundedTotal = monthTotals.map { it.refunded }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), 0.0)

    suspend fun transactionById(id: Long) = repo.getById(id)

    fun getRefundsForTransaction(txId: Long) = repo.refundDao.getByOriginalId(txId)

    fun candidateOriginalExpenses(refund: RefundRecord) = repo.getByTimeRange(
        refund.refundTime - RefundReconciler.ORIGINAL_MATCH_LOOKBACK_MS, refund.refundTime
    ).map { rows ->
        RefundReconciler.rankOriginalCandidates(rows, refund).candidates.map { it.transaction }
    }.flowOn(Dispatchers.Default)

    private fun refundAction(action: suspend () -> Boolean) {
        viewModelScope.launch {
            if (!action()) {
                android.widget.Toast.makeText(getApplication(), "操作未完成，请检查账单与分类", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun linkPendingRefund(refundId: Long, txId: Long) = refundAction {
        RefundReconciler.linkPendingRefund(db, refundId, txId)
    }

    fun convertPendingRefundToIncome(refundId: Long) = refundAction {
        val income = db.categoryDao().getAllOnce().filter { it.type == "income" }
        val category = income.firstOrNull { it.name == "其他" } ?: income.firstOrNull()
        category != null && RefundReconciler.convertPendingRefundToIncome(db, refundId, category.id)
    }

    fun ignorePendingRefund(refundId: Long) = refundAction {
        RefundReconciler.ignorePendingRefund(db, refundId)
    }

    fun deleteRefund(refundId: Long) = refundAction {
        RefundReconciler.deleteRefundAndRecompute(db, refundId)
    }

    val categories: StateFlow<List<Category>> = categoryRepo.getAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun refreshDateRange() {
        dateTick.value = DateUtil.getTodayStartTime()
    }

    fun setInitialBalance(amount: Double) {
        balanceLoad.cancel()
        val safe = if (amount.isNaN() || amount.isInfinite()) 0.0 else amount
        prefs.edit().putString(KEY_INITIAL_BALANCE, safe.toString()).apply()
        _initialBalance.value = safe
    }

    fun previousMonth() {
        _selectedYearMonth.value = DateUtil.shiftYearMonth(_selectedYearMonth.value, -1)
    }

    fun nextMonth() {
        val next = DateUtil.shiftYearMonth(_selectedYearMonth.value, 1)
        // 不允许翻到未来月
        if (next <= DateUtil.getCurrentYearMonth()) {
            _selectedYearMonth.value = next
        }
    }

    fun goToCurrentMonth() {
        _selectedYearMonth.value = DateUtil.getCurrentYearMonth()
    }

    fun isCurrentMonth(): Boolean =
        _selectedYearMonth.value == DateUtil.getCurrentYearMonth()

    fun getCategoryName(categoryId: Long?, categories: List<Category>): String {
        return categories.find { it.id == categoryId }?.name ?: "其他"
    }

    fun getCategoryColor(categoryId: Long?, categories: List<Category>): Long? {
        return categories.find { it.id == categoryId }?.color
    }

    fun updateTransactionCategory(transaction: Transaction, categoryId: Long?) {
        viewModelScope.launch {
            repo.update(transaction.copy(categoryId = categoryId))
            rememberCategory(transaction.merchant, categoryId)
        }
    }

    fun updateTransaction(transaction: Transaction) {
        viewModelScope.launch {
            val previous = repo.getById(transaction.id)
            repo.update(transaction)
            if (previous?.categoryId != transaction.categoryId) {
                rememberCategory(transaction.merchant, transaction.categoryId)
            }
        }
    }

    private fun rememberCategory(merchant: String?, categoryId: Long?) {
        if (categoryId == null) return
        val categoryName = categories.value.find { it.id == categoryId }?.name ?: return
        SmartCategorizer.saveMerchantCategory(
            getApplication(),
            merchant.orEmpty(),
            categoryId,
            categoryName
        )
    }

    fun deleteTransaction(transaction: Transaction) {
        viewModelScope.launch {
            repo.delete(transaction)
        }
    }
}
