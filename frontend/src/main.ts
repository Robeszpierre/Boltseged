import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { createRouter, createWebHistory } from 'vue-router'
import App from './App.vue'
import Login from './views/Login.vue'
import Dashboard from './views/Dashboard.vue'
import Shipments from './views/Shipments.vue'
import NewShipment from './views/NewShipment.vue'
import Pickup from './views/Pickup.vue'
import ShipmentDetail from './views/ShipmentDetail.vue'
import CompanyProfile from './views/CompanyProfile.vue'
import Account from './views/Account.vue'
import Billing from './views/Billing.vue'
import AdminDashboard from './views/AdminDashboard.vue'
import AdminCustomers from './views/AdminCustomers.vue'
import AdminBilling from './views/AdminBilling.vue'
import AdminShipments from './views/AdminShipments.vue'
import AdminShipmentDetail from './views/AdminShipmentDetail.vue'
import { authReady, loggedIn, restoreSession, role } from './auth'
import './style.css'
import './billing.css'

const routes = [
  { path: '/login', component: Login, meta: { public: true } },
  { path: '/', redirect: '/dashboard' },
  { path: '/dashboard', component: Dashboard },
  { path: '/shipments', component: Shipments },
  { path: '/billing', component: Billing },
  { path: '/pickup', component: Pickup },
  { path: '/company-profile', component: CompanyProfile },
  { path: '/account', component: Account },
  { path: '/shipments/new', component: NewShipment },
  { path: '/shipments/:id', component: ShipmentDetail },
  { path: '/admin', component: AdminDashboard, meta: { admin: true } },
  { path: '/admin/customers', component: AdminCustomers, meta: { admin: true } },
  { path: '/admin/billing', component: AdminBilling, meta: { admin: true } },
  { path: '/admin/shipments', component: AdminShipments, meta: { admin: true } },
  { path: '/admin/shipments/:id', component: AdminShipmentDetail, meta: { admin: true } },
]
const router = createRouter({ history: createWebHistory(), routes })
router.beforeEach(async to => {
  if (!authReady.value) await restoreSession()
  if (to.meta.public) return loggedIn() ? '/dashboard' : true
  if (!loggedIn()) return '/login'
  if (to.meta.admin && role.value !== 'ADMIN') return '/dashboard'
  return true
})
createApp(App).use(createPinia()).use(router).mount('#app')
