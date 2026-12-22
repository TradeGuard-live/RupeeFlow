package com.naman.rupeeflow.ui.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.*
import androidx.navigation.navArgument
import com.naman.rupeeflow.ui.AppViewModelProvider
import com.naman.rupeeflow.ui.screens.analytics.AnalyticsScreen
import com.naman.rupeeflow.ui.screens.analytics.AnalyticsViewModel
import com.naman.rupeeflow.ui.screens.friends.FriendDetailScreen
import com.naman.rupeeflow.ui.screens.friends.FriendsScreen
import com.naman.rupeeflow.ui.screens.friends.FriendsViewModel
import com.naman.rupeeflow.ui.screens.overview.OverviewScreen
import com.naman.rupeeflow.ui.screens.overview.OverviewViewModel
import com.naman.rupeeflow.ui.screens.pending.PendingTransactionsScreen
import com.naman.rupeeflow.ui.screens.pending.PendingTransactionsViewModel
import com.naman.rupeeflow.ui.screens.settings.SettingsScreen
import com.naman.rupeeflow.ui.screens.settings.SettingsViewModel
import com.naman.rupeeflow.ui.screens.transactions.TransactionsScreen
import com.naman.rupeeflow.ui.screens.transactions.TransactionsViewModel
import com.naman.rupeeflow.ui.theme.AppTheme
import com.naman.rupeeflow.ui.theme.MidnightDark

@Composable
fun RupeeFlowApp(
    navController: NavHostController = rememberNavController()
) {
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    val overviewViewModel: OverviewViewModel = viewModel(factory = AppViewModelProvider.Factory)
    val overviewState by overviewViewModel.uiState.collectAsState()
    val pendingCount = overviewState.pendingTransactions.size

    val showBottomBar = currentRoute in BottomNavItems.map { it.route }

    Scaffold(
        containerColor = AppTheme.colors.background,
        bottomBar = {
            if (showBottomBar) {
                RupeeFlowBottomBar(
                    currentRoute = currentRoute,
                    pendingCount = pendingCount,
                    onNavigate = { screen ->
                        if (currentRoute != screen.route) {
                            navController.navigate(screen.route) {
                                popUpTo(Screen.Overview.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    }
                )
            }
        }
    ) { paddingValues ->
        NavHost(
            navController = navController,
            startDestination = Screen.Overview.route,
            modifier = Modifier.padding(paddingValues)
        ) {
            // 1. Overview
            composable(Screen.Overview.route) {
                OverviewScreen(
                    viewModel = overviewViewModel,
                    onNavigateToTransactions = {
                        navController.navigate(Screen.Transactions.route)
                    },
                    onNavigateToFriends = {
                        navController.navigate(Screen.Friends.route)
                    },
                    onNavigateToFriendDetail = { friendId ->
                        navController.navigate(Screen.FriendDetail.createRoute(friendId))
                    },
                    onNavigateToPending = {
                        navController.navigate(Screen.PendingTransactions.route)
                    },
                    onNavigateToSplitPro = {
                        navController.navigate(Screen.SplitPro.route)
                    },
                    onNavigateToExpenseGroups = {
                        navController.navigate(Screen.ExpenseGroups.route)
                    },
                    onNavigateToReports = {
                        navController.navigate(Screen.ReportGenerator.createRoute())
                    },
                    onNavigateToCalendar = {
                        navController.navigate(Screen.Calendar.route)
                    },
                    onNavigateToSavingsGoals = {
                        navController.navigate(Screen.SavingsGoals.route)
                    },
                    onNavigateToUpiPayment = {
                        navController.navigate(Screen.UpiPayment.route)
                    }
                )
            }

            // 2. Transactions
            composable(Screen.Transactions.route) {
                val transactionsViewModel: TransactionsViewModel = viewModel(factory = AppViewModelProvider.Factory)
                TransactionsScreen(
                    viewModel = transactionsViewModel,
                    onNavigateToPending = {
                        navController.navigate(Screen.PendingTransactions.route)
                    },
                    onNavigateToTripDetail = { tripId ->
                        navController.navigate(Screen.ExpenseGroupDetail.createRoute(tripId))
                    }
                )
            }

            // 3. Friends
            composable(Screen.Friends.route) {
                val friendsViewModel: FriendsViewModel = viewModel(factory = AppViewModelProvider.Factory)
                FriendsScreen(
                    viewModel = friendsViewModel,
                    onNavigateToFriendDetail = { friendId ->
                        navController.navigate(Screen.FriendDetail.createRoute(friendId))
                    },
                    onNavigateToSplitPro = {
                        navController.navigate(Screen.SplitPro.route)
                    }
                )
            }

            // Friend Detail
            composable(
                route = Screen.FriendDetail.route,
                arguments = listOf(navArgument("friendId") { type = NavType.LongType })
            ) { backStackEntry ->
                val friendId = backStackEntry.arguments?.getLong("friendId") ?: 0L
                val friendDetailViewModel = viewModel(
                    factory = AppViewModelProvider.friendDetailFactory(friendId)
                ) as com.naman.rupeeflow.ui.screens.friends.FriendDetailViewModel

                FriendDetailScreen(
                    viewModel = friendDetailViewModel,
                    onNavigateBack = { navController.popBackStack() }
                )
            }

            // 4. Analytics
            composable(Screen.Analytics.route) {
                val analyticsViewModel: AnalyticsViewModel = viewModel(factory = AppViewModelProvider.Factory)
                AnalyticsScreen(viewModel = analyticsViewModel)
            }

            // 5. Settings
            composable(Screen.Settings.route) {
                val settingsViewModel: SettingsViewModel = viewModel(factory = AppViewModelProvider.Factory)
                SettingsScreen(
                    viewModel = settingsViewModel,
                    onNavigateToPending = {
                        navController.navigate(Screen.PendingTransactions.route)
                    },
                    onNavigateToReportGenerator = {
                        navController.navigate(Screen.ReportGenerator.createRoute())
                    },
                    onNavigateToExpenseGroups = {
                        navController.navigate(Screen.ExpenseGroups.route)
                    },
                    onNavigateToTagManagement = {
                        navController.navigate(Screen.TagManagement.route)
                    }
                )
            }

            // Expense Groups / Trips Management
            composable(Screen.ExpenseGroups.route) {
                val expenseGroupViewModel: com.naman.rupeeflow.ui.screens.groups.ExpenseGroupViewModel = viewModel(factory = AppViewModelProvider.Factory)
                com.naman.rupeeflow.ui.screens.groups.ExpenseGroupsScreen(
                    viewModel = expenseGroupViewModel,
                    onNavigateBack = { navController.popBackStack() },
                    onNavigateToGroupDetail = { groupId ->
                        navController.navigate(Screen.ExpenseGroupDetail.createRoute(groupId))
                    }
                )
            }

            // Expense Group Detail
            composable(
                route = Screen.ExpenseGroupDetail.route,
                arguments = listOf(navArgument("groupId") { type = NavType.LongType })
            ) { backStackEntry ->
                val groupId = backStackEntry.arguments?.getLong("groupId") ?: 0L
                val expenseGroupViewModel: com.naman.rupeeflow.ui.screens.groups.ExpenseGroupViewModel = viewModel(factory = AppViewModelProvider.Factory)
                com.naman.rupeeflow.ui.screens.groups.ExpenseGroupDetailScreen(
                    groupId = groupId,
                    viewModel = expenseGroupViewModel,
                    onNavigateBack = { navController.popBackStack() },
                    onNavigateToFriendDetail = { friendId ->
                        navController.navigate(Screen.FriendDetail.createRoute(friendId))
                    },
                    onNavigateToReportGenerator = { targetGroupId ->
                        navController.navigate(Screen.ReportGenerator.createRoute(targetGroupId))
                    }
                )
            }

            // PDF Expense Report Generator
            composable(
                route = Screen.ReportGenerator.route,
                arguments = listOf(
                    navArgument("groupId") {
                        type = NavType.LongType
                        defaultValue = -1L
                    }
                )
            ) { backStackEntry ->
                val groupId = backStackEntry.arguments?.getLong("groupId") ?: -1L
                val reportViewModel: com.naman.rupeeflow.ui.screens.report.ReportGeneratorViewModel = viewModel(factory = AppViewModelProvider.Factory)
                androidx.compose.runtime.LaunchedEffect(groupId) {
                    if (groupId > 0L) {
                        reportViewModel.initTripReport(groupId)
                    }
                }
                com.naman.rupeeflow.ui.screens.report.ReportGeneratorScreen(
                    viewModel = reportViewModel,
                    onNavigateBack = { navController.popBackStack() }
                )
            }

            // Pending Transactions Review
            composable(Screen.PendingTransactions.route) {
                val pendingViewModel: PendingTransactionsViewModel = viewModel(factory = AppViewModelProvider.Factory)
                PendingTransactionsScreen(
                    viewModel = pendingViewModel,
                    onNavigateBack = { navController.popBackStack() }
                )
            }

            // Direct UPI Payment Initiation & Pending UPI Management
            composable(Screen.UpiPayment.route) {
                val upiPaymentViewModel: com.naman.rupeeflow.ui.screens.upi.UpiPaymentViewModel = viewModel(factory = AppViewModelProvider.Factory)
                com.naman.rupeeflow.ui.screens.upi.UpiPaymentScreen(
                    viewModel = upiPaymentViewModel,
                    onNavigateBack = { navController.popBackStack() }
                )
            }

            // Calendar Screen
            composable(Screen.Calendar.route) {
                val transactionsViewModel: TransactionsViewModel = viewModel(factory = AppViewModelProvider.Factory)
                com.naman.rupeeflow.ui.screens.calendar.CalendarScreen(
                    viewModel = transactionsViewModel,
                    onNavigateBack = { navController.popBackStack() }
                )
            }

            composable("shared_groups?token={token}&localGroupId={localGroupId}", arguments = listOf(navArgument("token") { defaultValue = "" }, navArgument("localGroupId") { type = NavType.LongType; defaultValue = 0L })) { entry ->
                com.naman.rupeeflow.ui.screens.shared.SharedGroupsScreen(entry.arguments?.getString("token").orEmpty(), entry.arguments?.getLong("localGroupId")?.takeIf { it > 0 }) { navController.popBackStack() }
            }
            // Split Pro Section (Dashboard)
            composable(Screen.SplitPro.route) {
                val splitProViewModel: com.naman.rupeeflow.ui.screens.splitpro.SplitProViewModel = viewModel(factory = AppViewModelProvider.Factory)
                com.naman.rupeeflow.ui.screens.splitpro.SplitProScreen(
                    viewModel = splitProViewModel,
                    onNavigateToSharedGroups = { navController.navigate("shared_groups") },
                    onNavigateBack = { navController.popBackStack() },
                    onNavigateToGroupDetail = { groupId ->
                        navController.navigate(Screen.SplitProGroupDetail.createRoute(groupId))
                    },
                    onNavigateToSettings = {
                        navController.navigate(Screen.SplitProSettings.route)
                    },
                    onNavigateToReportGenerator = {
                        navController.navigate(Screen.ReportGenerator.createRoute())
                    }
                )
            }

            // Split Pro Group Detail
            composable(
                route = Screen.SplitProGroupDetail.route,
                arguments = listOf(navArgument("groupId") { type = NavType.LongType })
            ) { backStackEntry ->
                val groupId = backStackEntry.arguments?.getLong("groupId") ?: 0L
                val splitProViewModel: com.naman.rupeeflow.ui.screens.splitpro.SplitProViewModel = viewModel(factory = AppViewModelProvider.Factory)
                com.naman.rupeeflow.ui.screens.splitpro.SplitProGroupDetailScreen(
                    groupId = groupId,
                    onEnableCloudSharing = { id -> navController.navigate("shared_groups?localGroupId=$id") },
                    viewModel = splitProViewModel,
                    onNavigateBack = { navController.popBackStack() },
                    onNavigateToReportGenerator = { targetGroupId ->
                        navController.navigate(Screen.ReportGenerator.createRoute(targetGroupId))
                    }
                )
            }

            // Split Pro Settings
            composable(Screen.SplitProSettings.route) {
                val app = (androidx.compose.ui.platform.LocalContext.current.applicationContext as com.naman.rupeeflow.RupeeFlowApplication)
                com.naman.rupeeflow.ui.screens.splitpro.SplitProSettingsScreen(
                    userPreferencesRepository = app.appContainer.userPreferencesRepository,
                    onNavigateBack = { navController.popBackStack() }
                )
            }

            // Savings Goals Dashboard
            composable(Screen.SavingsGoals.route) {
                val savingsViewModel: com.naman.rupeeflow.ui.screens.savings.SavingsGoalsViewModel = viewModel(factory = AppViewModelProvider.Factory)
                com.naman.rupeeflow.ui.screens.savings.SavingsGoalsScreen(
                    viewModel = savingsViewModel,
                    onNavigateBack = { navController.popBackStack() },
                    onNavigateToGoalDetail = { goalId ->
                        navController.navigate(Screen.SavingsGoalDetail.createRoute(goalId))
                    }
                )
            }

            // Savings Goal Detail Screen
            composable(
                route = Screen.SavingsGoalDetail.route,
                arguments = listOf(navArgument("goalId") { type = NavType.LongType })
            ) { backStackEntry ->
                val goalId = backStackEntry.arguments?.getLong("goalId") ?: 0L
                val detailViewModel: com.naman.rupeeflow.ui.screens.savings.SavingsGoalDetailViewModel = viewModel(factory = AppViewModelProvider.Factory)
                androidx.compose.runtime.LaunchedEffect(goalId) {
                    detailViewModel.loadGoal(goalId)
                }
                com.naman.rupeeflow.ui.screens.savings.SavingsGoalDetailScreen(
                    goalId = goalId,
                    viewModel = detailViewModel,
                    onNavigateBack = { navController.popBackStack() }
                )
            }

            // ✅ Spending Tag Management Screen
            composable(Screen.TagManagement.route) {
                val tagViewModel: com.naman.rupeeflow.ui.screens.tags.TagManagementViewModel = viewModel(factory = AppViewModelProvider.Factory)
                com.naman.rupeeflow.ui.screens.tags.TagManagementScreen(
                    viewModel = tagViewModel,
                    onNavigateBack = { navController.popBackStack() }
                )
            }

            // ✅ Shareable UPI Payment Link Handler Screen (App Links + rupeeflow://pay)
            composable(
                route = Screen.PaymentLink.route,
                arguments = listOf(navArgument("url") { type = NavType.StringType; defaultValue = "" })
            ) { backStackEntry ->
                val rawUrl = backStackEntry.arguments?.getString("url").orEmpty()
                com.naman.rupeeflow.ui.screens.upi.PaymentLinkScreen(
                    rawLinkUrl = rawUrl,
                    onNavigateBack = { navController.popBackStack() }
                )
            }
        }
    }
}
