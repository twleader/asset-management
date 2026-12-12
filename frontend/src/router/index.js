import { createRouter, createWebHistory } from 'vue-router'
import { useAuthStore } from '@/stores/authStore'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/',
      redirect: '/dashboard'
    },
    {
      path: '/dashboard',
      name: 'Dashboard',
      component: () => import('@/views/DashboardView.vue'),
      meta: { title: '總覽儀表板', icon: 'DataLine' }
    },
    {
      path: '/snapshots',
      name: 'Snapshots',
      component: () => import('@/views/SnapshotListView.vue'),
      meta: { title: '資產快照', icon: 'Calendar' }
    },
    {
      path: '/snapshots/new',
      name: 'SnapshotNew',
      component: () => import('@/views/SnapshotFormView.vue'),
      meta: { title: '新增快照', hidden: true }
    },
    {
      path: '/snapshots/:id',
      name: 'SnapshotDetail',
      component: () => import('@/views/SnapshotDetailView.vue'),
      meta: { title: '快照詳情', hidden: true }
    },
    {
      path: '/snapshots/:id/edit',
      name: 'SnapshotEdit',
      component: () => import('@/views/SnapshotFormView.vue'),
      meta: { title: '管理資產', hidden: true }
    },
    {
      path: '/history',
      name: 'History',
      component: () => import('@/views/AssetHistoryView.vue'),
      meta: { title: '歷年資產管理', icon: 'TrendCharts' }
    },
    {
      path: '/realized-gains',
      name: 'RealizedGains',
      component: () => import('@/views/RealizedGainView.vue'),
      meta: { title: '已實現損益', icon: 'Money' }
    },
    {
      path: '/transactions',
      name: 'Transactions',
      component: () => import('@/views/TransactionView.vue'),
      meta: { title: '交易紀錄', icon: 'Tickets' }
    },
    {
      path: '/annual-dividends',
      name: 'AnnualDividends',
      component: () => import('@/views/AnnualDividendsView.vue'),
      meta: { title: '年度配息統計', icon: 'Coin' }
    },
    {
      path: '/trading-calendar',
      name: 'TradingCalendar',
      component: () => import('@/views/TradingCalendarView.vue'),
      meta: { title: '交易日曆', icon: 'AlarmClock' }
    },
    {
      path: '/exchange-rate',
      name: 'ExchangeRate',
      component: () => import('@/views/ExchangeRateView.vue'),
      meta: { title: '台幣兌美元', icon: 'Money' }
    },
    {
      path: '/commodity-price',
      name: 'CommodityPrice',
      component: () => import('@/views/CommodityPriceView.vue'),
      meta: { title: '油價金價', icon: 'Sunny' }
    },
    {
      path: '/schedule-list',
      name: 'ScheduleList',
      component: () => import('@/views/ScheduleListView.vue'),
      meta: { title: '排程列表', icon: 'Clock' }
    },
    {
      path: '/crawler-data',
      name: 'CrawlerData',
      component: () => import('@/views/CrawlerDataView.vue'),
      meta: { title: '爬蟲資訊查詢', icon: 'Search' }
    },
    {
      path: '/open-api',
      name: 'OpenApi',
      component: () => import('@/views/OpenApiView.vue'),
      meta: { title: '開放 API', icon: 'Connection' }
    },
    {
      path: '/fubon-api',
      name: 'FubonApi',
      component: () => import('@/views/FubonApiView.vue'),
      meta: { title: '富邦證 API', icon: 'Coin' }
    },
    {
      path: '/api-error-logs',
      name: 'ApiErrorLogs',
      component: () => import('@/views/ApiErrorLogsView.vue'),
      meta: { title: 'API logs 查詢', icon: 'Document', requiresAdmin: true }
    },
    {
      path: '/ai-flow',
      name: 'AiFlow',
      component: () => import('@/views/AiFlowView.vue'),
      meta: { title: 'AI 判斷流程', icon: 'Share', requiresAdmin: true }
    },
    {
      path: '/gdp-twse',
      name: 'GdpTwse',
      component: () => import('@/views/GdpTwseView.vue'),
      meta: { title: '股市大盤查詢', icon: 'TrendCharts' }
    },
    {
      path: '/performance-comparison',
      name: 'PerformanceComparison',
      component: () => import('@/views/PerformanceComparisonView.vue'),
      meta: { title: '績效比較', icon: 'Histogram' }
    },
    {
      path: '/today-market-analysis',
      name: 'TodayMarketAnalysis',
      component: () => import('@/views/TodayMarketAnalysisView.vue'),
      meta: { title: '今日股市分析', icon: 'Sunrise' }
    },
    {
      path: '/investment-reports',
      name: 'InvestmentReports',
      component: () => import('@/views/InvestmentReportsView.vue'),
      meta: { title: '投資報告', icon: 'Document', requiresAdmin: true }
    },
    {
      path: '/trading-radar',
      name: 'TradingRadar',
      component: () => import('@/views/TradingRadarView.vue'),
      meta: { title: '今日交易雷達', icon: 'Aim' }
    },
    {
      path: '/asset-allocation-advice',
      name: 'AssetAllocationAdvice',
      component: () => import('@/views/AssetAllocationAdviceView.vue'),
      meta: { title: '資產配置建議', icon: 'Compass' }
    },
    {
      path: '/stocks',
      name: 'StockMonitor',
      component: () => import('@/views/StockMonitorView.vue'),
      meta: { title: '股票觀察', icon: 'View' }
    },
    {
      path: '/stock-alerts',
      redirect: { path: '/stocks', query: { tab: 'alert' } },
      meta: { hidden: true }
    },
    {
      path: '/watch-stocks',
      redirect: { path: '/stocks', query: { tab: 'watch' } },
      meta: { hidden: true }
    },
    {
      path: '/settings/banks',
      name: 'BankSettings',
      component: () => import('@/views/BankSettingsView.vue'),
      meta: { title: '銀行設定', icon: 'Setting' }
    },
    {
      path: '/settings/brokers',
      name: 'BrokerSettings',
      component: () => import('@/views/BrokerSettingsView.vue'),
      meta: { title: '券商設定', icon: 'Setting' }
    },
    {
      path: '/settings/deposit-types',
      name: 'DepositTypeSettings',
      component: () => import('@/views/DepositTypeSettingsView.vue'),
      meta: { title: '存款類型設定', icon: 'Setting' }
    },
    {
      path: '/settings/market-types',
      name: 'MarketTypeSettings',
      component: () => import('@/views/MarketTypeSettingsView.vue'),
      meta: { title: '市場類型設定', icon: 'Setting' }
    },
    {
      path: '/settings/asset-classes',
      name: 'AssetClassSettings',
      component: () => import('@/views/AssetClassSettingsView.vue'),
      meta: { title: '資產類別歸類', icon: 'Setting' }
    },
    {
      path: '/settings/transit-fund-types',
      name: 'TransitFundTypeSettings',
      component: () => import('@/views/TransitFundTypeSettingsView.vue'),
      meta: { title: '在途款項類型設定', icon: 'Setting' }
    },
    {
      path: '/settings/funds',
      name: 'FundSettings',
      component: () => import('@/views/FundSettingsView.vue'),
      meta: { title: '信託基金設定', icon: 'Setting' }
    },
    {
      path: '/payment-accounts',
      name: 'PaymentAccountSettings',
      component: () => import('@/views/PaymentAccountSettingsView.vue'),
      meta: { title: '自動代繳', icon: 'Tickets' }
    },
    {
      path: '/settings/payment-accounts',
      redirect: '/payment-accounts',
      meta: { hidden: true }
    },
    {
      path: '/settings/backup-restore',
      name: 'BackupRestore',
      component: () => import('@/views/BackupRestoreView.vue'),
      // Requirement 28：備份/還原僅管理者
      meta: { title: '備份/還原 資料', icon: 'Setting', requiresAdmin: true }
    },
    {
      path: '/settings/users',
      name: 'UserManagement',
      component: () => import('@/views/UserManagementView.vue'),
      // Requirement 28：使用者管理僅管理者
      meta: { title: '使用者管理', icon: 'User', requiresAdmin: true }
    },
    {
      path: '/settings/role-features',
      name: 'RoleFeatureSettings',
      component: () => import('@/views/RoleFeatureSettingsView.vue'),
      // Requirement 134 / Task 407：角色功能管理僅管理者
      meta: { title: '角色功能管理', icon: 'Grid', requiresAdmin: true }
    },
    {
      path: '/settings/notifications',
      name: 'NotificationSettings',
      component: () => import('@/views/NotificationSettingsView.vue'),
      meta: { title: '警示通知設定', icon: 'Bell' }
    },
    {
      path: '/pending',
      name: 'PendingApproval',
      component: () => import('@/views/PendingApprovalView.vue'),
      meta: { title: '等待核准', hidden: true }
    },
  ]
})

// Requirement 28：登入 / 待核准 / ADMIN-only 守門
router.beforeEach(async (to) => {
  document.title = `${to.meta.title || '資產管理'} | 資產管理系統`
  const auth = useAuthStore()
  if (!auth.loaded) {
    await auth.fetchMe()
  }
  if (!auth.isLoggedIn) {
    auth.login()
    return false
  }
  if (auth.isPending) {
    return to.path === '/pending' ? true : '/pending'
  }
  if (to.path === '/pending') {
    return '/dashboard'
  }
  if (to.meta.requiresAdmin && !auth.isAdmin) {
    return '/dashboard'
  }
  // Requirement 134 / Task 407：一般使用者角色被管理者關閉的功能，直接輸入網址也導回首頁
  if (!auth.isAdmin && auth.disabledFeatureCodes.includes(to.path)) {
    return '/dashboard'
  }
  return true
})

export default router
