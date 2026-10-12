export const DHL_TEXT_ERROR = 'A DHL csak latin, ékezet nélküli karaktereket fogad el ebben a mezőben.'

const fallbacks: Record<string, string> = {
  ł: 'l', Ł: 'L', ø: 'o', Ø: 'O', ß: 'ss', æ: 'ae', Æ: 'AE', œ: 'oe', Œ: 'OE',
  đ: 'd', Đ: 'D', ð: 'd', Ð: 'D', þ: 'th', Þ: 'TH', ħ: 'h', Ħ: 'H', ı: 'i', İ: 'I', ŋ: 'n', Ŋ: 'N',
}

export function normalizeDhlText(value: string): string {
  return value
    .normalize('NFD')
    .replace(/\p{M}+/gu, '')
    .replace(/[łŁøØßæÆœŒđĐðÐþÞħĦıİŋŊ]/g, character => fallbacks[character])
}

export function isDhlSafeText(value: string): boolean {
  return /^[\x00-\x7F]*$/.test(value)
}
