export interface BillingAccount {
  id: string
  role: string
  customerBillingExcluded: boolean
  companyName?: string | null
  billingName?: string | null
  contactName?: string | null
  email: string
  taxNumber?: string | null
}

type AccountPage = BillingAccount[] | { content: BillingAccount[]; last?: boolean; totalPages?: number; number?: number }

export async function loadAllBillingAccounts(fetchPage: (page: number) => Promise<AccountPage>): Promise<BillingAccount[]> {
  const byId = new Map<string, BillingAccount>()
  for (let page = 0; ; page++) {
    const response = await fetchPage(page)
    const content = Array.isArray(response) ? response : response.content
    for (const account of content) byId.set(account.id, account)
    if (Array.isArray(response) || response.last === true || page + 1 >= (response.totalPages ?? Infinity) || !content.length) break
  }
  return [...byId.values()]
}

export function billingAccountName(account: BillingAccount): string {
  return [account.companyName, account.billingName, account.contactName, account.email]
    .find(value => typeof value === 'string' && value.trim())?.trim() || 'Ismeretlen ügyfél'
}

export function billingAccountMatches(account: BillingAccount, search: string): boolean {
  const term = search.trim().toLocaleLowerCase('hu-HU')
  return !term || [account.companyName, account.billingName, account.contactName, account.email, account.taxNumber]
    .filter(Boolean).join(' ').toLocaleLowerCase('hu-HU').includes(term)
}
