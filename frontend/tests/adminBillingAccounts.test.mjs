import assert from 'node:assert/strict'
import test from 'node:test'
import { billingAccountMatches, billingAccountName, loadAllBillingAccounts } from '../src/adminBillingAccounts.ts'

test('loads and searches all pages beyond 100 accounts, including excluded accounts', async () => {
  const source = Array.from({ length: 120 }, (_, index) => ({
    id: `account-${index}`, role: 'CUSTOMER', customerBillingExcluded: index === 110,
    companyName: `Company ${String(index).padStart(3, '0')}`, email: `customer${index}@example.com`,
  }))
  source[110] = { ...source[110], companyName: 'Woodlandgoodlife Kft.', email: 'woodlandgoodlife@gmail.com' }
  const requested = []
  const accounts = await loadAllBillingAccounts(async page => {
    requested.push(page)
    const content = page === 0 ? source.slice(0, 60) : page === 1 ? [source[59], ...source.slice(60)] : []
    return { content, last: page === 1, totalPages: 2, number: page }
  })

  assert.deepEqual(requested, [0, 1])
  assert.equal(accounts.length, 120)
  const woodland = accounts.find(account => billingAccountMatches(account, 'woodlandgoodlife@gmail.com'))
  assert.equal(woodland?.companyName, 'Woodlandgoodlife Kft.')
  assert.equal(woodland?.customerBillingExcluded, true)
  assert.equal(accounts.filter(account => billingAccountMatches(account, 'Woodlandgoodlife')).length, 1)
})

test('supports the current unpaged API and profile field fallbacks', async () => {
  const contact = { id: 'one', role: 'CUSTOMER', customerBillingExcluded: false,
    companyName: null, contactName: 'Nagy Anna', taxNumber: '12345678-1-42', email: 'anna@example.com' }
  const accounts = await loadAllBillingAccounts(async page => {
    assert.equal(page, 0)
    return [contact, { ...contact, id: 'two', companyName: 'Woodlandgoodlife Kft.' }]
  })
  assert.equal(accounts.length, 2)
  assert.equal(billingAccountName(contact), 'Nagy Anna')
  assert.equal(billingAccountMatches(contact, '12345678'), true)
  assert.equal(billingAccountMatches(contact, 'anna@'), true)
})
