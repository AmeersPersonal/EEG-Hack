import { test, expect } from '@playwright/test'

const offer = { id: '1', title: 'Dinner', partner: 'LAVA', simulated: true, reason: 'Near the game' }

test.beforeEach(async ({ page }) => {
  await page.route('**/pigeon.glb', route => route.abort())
  await page.route('**/api/**', route => route.fulfill({ json: { signedIn: false } }))
})

test('an incomplete question still accepts a reply and a priced offer reaches review', async ({ page }) => {
  const replies = [
    { kind: 'question', question: { prompt: 'Which team?', fields: null } },
    { kind: 'offer', offer: { ...offer, priceCents: 2500 } },
    { kind: 'done', say: 'Finished' },
  ]
  await page.route('**/api/turns', route => route.fulfill({ json: { conversationId: 'abc', ...replies.shift() } }))
  await page.goto('/')
  await page.getByText('Surprise me').click()
  await page.getByPlaceholder('Your answer').fill('Knicks')
  await page.getByRole('button', { name: 'Continue' }).click()
  await page.getByText('Add to cart').click()
  await page.getByText('Review cart').click()
  await page.getByText('Continue to checkout').click()
  await expect(page.getByRole('button', { name: 'Pay with Bilt' })).toBeEnabled()
  await expect(page.getByText('$25.00').first()).toBeVisible()
})

test('an unpriced offer can only be skipped', async ({ page }) => {
  await page.route('**/api/turns', route => route.fulfill({ json: route.request().postDataJSON().action === 'skip'
    ? { kind: 'done', say: 'Skipped' }
    : { kind: 'offer', conversationId: 'abc', offer: { ...offer, priceCents: null } } }))
  await page.goto('/')
  await page.getByText('Surprise me').click()
  await expect(page.getByText('Add to cart')).toBeDisabled()
  await page.getByText('Not now').click()
  await expect(page.getByText('Skipped', { exact: true })).toBeVisible()
})

test('a saved mixed cart cannot bypass price checks via the checkout URL', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('bilt-concierge-cart', JSON.stringify([
    { id: '1', name: 'Dinner', partner: 'LAVA', priceCents: 0, priceMissing: true },
    { id: '2', name: 'Ride', partner: 'BILT', priceCents: 800 },
  ])))
  await page.goto('/#/checkout')
  await expect(page.getByRole('button', { name: 'Pay with Bilt' })).toHaveCount(0)
  await page.getByText('Back to cart').click()
  const proceed = page.getByText('Continue to checkout')
  await expect(proceed).toBeDisabled()
  await page.getByRole('button', { name: 'Remove Dinner' }).click()
  await expect(proceed).toBeEnabled()
})
