package com.naman.rupeeflow.ui

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.naman.rupeeflow.RupeeFlowApplication
import com.naman.rupeeflow.ui.screens.analytics.AnalyticsViewModel
import com.naman.rupeeflow.ui.screens.friends.FriendDetailViewModel
import com.naman.rupeeflow.ui.screens.friends.FriendsViewModel
import com.naman.rupeeflow.ui.screens.overview.OverviewViewModel
import com.naman.rupeeflow.ui.screens.pending.PendingTransactionsViewModel
import com.naman.rupeeflow.ui.screens.settings.SettingsViewModel
import com.naman.rupeeflow.ui.screens.transactions.TransactionsViewModel
import com.naman.rupeeflow.ui.screens.upi.UpiPaymentViewModel
import com.naman.rupeeflow.voice.viewmodel.VoiceAssistantViewModel

object AppViewModelProvider {
    val Factory = viewModelFactory {
        initializer {
            val app = rupeeFlowApplication()
            OverviewViewModel(
                transactionRepository = app.appContainer.transactionRepository,
                friendRepository = app.appContainer.friendRepository,
                settlementRepository = app.appContainer.settlementRepository,
                pendingTransactionRepository = app.appContainer.pendingTransactionRepository,
                categoryRepository = app.appContainer.categoryRepository,
                friendGroupRepository = app.appContainer.friendGroupRepository,
                expenseGroupRepository = app.appContainer.expenseGroupRepository,
                inputRankingRepository = app.appContainer.inputRankingRepository,
                savingsGoalRepository = app.appContainer.savingsGoalRepository,
                merchantPreferenceRepository = app.appContainer.merchantPreferenceRepository
            )
        }
        initializer {
            val app = rupeeFlowApplication()
            TransactionsViewModel(
                transactionRepository = app.appContainer.transactionRepository,
                categoryRepository = app.appContainer.categoryRepository,
                friendRepository = app.appContainer.friendRepository,
                settlementRepository = app.appContainer.settlementRepository,
                friendGroupRepository = app.appContainer.friendGroupRepository,
                expenseGroupRepository = app.appContainer.expenseGroupRepository,
                inputRankingRepository = app.appContainer.inputRankingRepository,
                pendingTransactionRepository = app.appContainer.pendingTransactionRepository,
                merchantPreferenceRepository = app.appContainer.merchantPreferenceRepository,
                tagRepository = app.appContainer.tagRepository
            )
        }
        initializer {
            val app = rupeeFlowApplication()
            FriendsViewModel(
                friendRepository = app.appContainer.friendRepository,
                transactionRepository = app.appContainer.transactionRepository,
                settlementRepository = app.appContainer.settlementRepository,
                friendGroupRepository = app.appContainer.friendGroupRepository
            )
        }
        initializer {
            val app = rupeeFlowApplication()
            AnalyticsViewModel(
                transactionRepository = app.appContainer.transactionRepository,
                categoryRepository = app.appContainer.categoryRepository,
                friendRepository = app.appContainer.friendRepository,
                settlementRepository = app.appContainer.settlementRepository,
                tagRepository = app.appContainer.tagRepository
            )
        }
        initializer {
            val app = rupeeFlowApplication()
            SettingsViewModel(
                userPreferencesRepository = app.appContainer.userPreferencesRepository,
                categoryRepository = app.appContainer.categoryRepository,
                backupRestoreRepository = app.appContainer.backupRestoreRepository,
                transactionRepository = app.appContainer.transactionRepository,
                pendingTransactionRepository = app.appContainer.pendingTransactionRepository,
                tagRepository = app.appContainer.tagRepository
            )
        }
        initializer {
            val app = rupeeFlowApplication()
            PendingTransactionsViewModel(
                pendingTransactionRepository = app.appContainer.pendingTransactionRepository,
                transactionRepository = app.appContainer.transactionRepository,
                categoryRepository = app.appContainer.categoryRepository,
                friendRepository = app.appContainer.friendRepository,
                settlementRepository = app.appContainer.settlementRepository,
                friendGroupRepository = app.appContainer.friendGroupRepository,
                merchantPreferenceRepository = app.appContainer.merchantPreferenceRepository,
                smartTransactionMatcher = app.appContainer.smartTransactionMatcher,
                userPreferencesRepository = app.appContainer.userPreferencesRepository
            )
        }
        initializer {
            val app = rupeeFlowApplication()
            VoiceAssistantViewModel(
                context = app.applicationContext,
                transactionRepository = app.appContainer.transactionRepository,
                friendRepository = app.appContainer.friendRepository,
                settlementRepository = app.appContainer.settlementRepository,
                categoryRepository = app.appContainer.categoryRepository,
                friendGroupRepository = app.appContainer.friendGroupRepository
            )
        }
        initializer {
            val app = rupeeFlowApplication()
            com.naman.rupeeflow.ui.screens.lock.AppLockViewModel(
                appLockManager = app.appContainer.appLockManager
            )
        }
        initializer {
            val app = rupeeFlowApplication()
            com.naman.rupeeflow.ui.screens.groups.ExpenseGroupViewModel(
                expenseGroupRepository = app.appContainer.expenseGroupRepository,
                transactionRepository = app.appContainer.transactionRepository,
                friendRepository = app.appContainer.friendRepository,
                friendGroupRepository = app.appContainer.friendGroupRepository,
                settlementRepository = app.appContainer.settlementRepository,
                categoryRepository = app.appContainer.categoryRepository
            )
        }
        initializer {
            val app = rupeeFlowApplication()
            com.naman.rupeeflow.ui.screens.report.ReportGeneratorViewModel(
                transactionRepository = app.appContainer.transactionRepository,
                categoryRepository = app.appContainer.categoryRepository,
                reportDraftRepository = app.appContainer.reportDraftRepository,
                expenseGroupRepository = app.appContainer.expenseGroupRepository,
                tagRepository = app.appContainer.tagRepository
            )
        }
        initializer {
            val app = rupeeFlowApplication()
            com.naman.rupeeflow.ui.screens.tags.TagManagementViewModel(
                tagRepository = app.appContainer.tagRepository,
                transactionRepository = app.appContainer.transactionRepository
            )
        }
        initializer {
            val app = rupeeFlowApplication()
            com.naman.rupeeflow.ui.screens.splitpro.SplitProViewModel(
                expenseGroupRepository = app.appContainer.expenseGroupRepository,
                transactionRepository = app.appContainer.transactionRepository,
                settlementRepository = app.appContainer.settlementRepository,
                friendRepository = app.appContainer.friendRepository,
                friendGroupRepository = app.appContainer.friendGroupRepository,
                categoryRepository = app.appContainer.categoryRepository,
                groupActivityRepository = app.appContainer.groupActivityRepository,
                userPreferencesRepository = app.appContainer.userPreferencesRepository
            )
        }
        initializer {
            val app = rupeeFlowApplication()
            com.naman.rupeeflow.ui.screens.savings.SavingsGoalsViewModel(
                savingsGoalRepository = app.appContainer.savingsGoalRepository
            )
        }
        initializer {
            val app = rupeeFlowApplication()
            com.naman.rupeeflow.ui.screens.savings.SavingsGoalDetailViewModel(
                savingsGoalRepository = app.appContainer.savingsGoalRepository
            )
        }
        initializer {
            val app = rupeeFlowApplication()
            UpiPaymentViewModel(
                transactionRepository = app.appContainer.transactionRepository,
                categoryRepository = app.appContainer.categoryRepository,
                upiPaymentReconciler = app.appContainer.upiPaymentReconciler,
                tagRepository = app.appContainer.tagRepository,
                merchantPreferenceRepository = app.appContainer.merchantPreferenceRepository
            )
        }
    }

    fun friendDetailFactory(friendId: Long): ViewModelProvider.Factory = viewModelFactory {
        initializer {
            val app = rupeeFlowApplication()
            FriendDetailViewModel(
                friendId = friendId,
                friendRepository = app.appContainer.friendRepository,
                transactionRepository = app.appContainer.transactionRepository,
                settlementRepository = app.appContainer.settlementRepository,
                categoryRepository = app.appContainer.categoryRepository,
                friendGroupRepository = app.appContainer.friendGroupRepository,
                userPreferencesRepository = app.appContainer.userPreferencesRepository
            )
        }
    }
}

fun CreationExtras.rupeeFlowApplication(): RupeeFlowApplication =
    (this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as RupeeFlowApplication)
