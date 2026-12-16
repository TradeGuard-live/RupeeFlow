# Hosting Shareable RupeeFlow UPI Payment Links

RupeeFlow generates HTTPS payment links using a backendless static landing page plus Android App Links (avoiding deprecated Firebase Dynamic Links).

## 1. Hosted Landing Page Assets

Static files are located in `hosting/payment-page/`:
- `index.html` — validates `rid`, `pa`, `am`, `cu=INR`, checks expiry (`exp`), launches standard `upi://pay` intent, provides Copy UPI ID and fallback instructions when no UPI app intercepts the intent, and works cleanly on phones without RupeeFlow installed.
- `.well-known/assetlinks.json` — enables verified Android App Links when opening `https://<your-domain>/pay` on devices with RupeeFlow installed.

## 2. Configure Your Domain in Gradle

By default, builds configure `PAYMENT_LINK_BASE_URL` to `https://rupeeflow-pay.web.app/pay`.
To deploy under your own domain (Firebase Hosting, Cloudflare Pages, Netlify, Vercel, or GitHub Pages):

1. Deploy the `hosting/payment-page/` directory at `/pay` (with `.well-known/assetlinks.json` served at root `/.well-known/assetlinks.json` with `application/json`).
2. Replace `REPLACE_WITH_PRODUCTION_RELEASE_CERT_SHA256` with your release keystore SHA-256 fingerprint (`keytool -list -v`).
3. Set your URL in `gradle.properties` or via Gradle CLI property:

```properties
RUPEEFLOW_PAYMENT_LINK_BASE_URL=https://pay.yourdomain.com/pay
```

4. If your domain is not yet deployed to public hosting, links can still be created and parsed locally inside RupeeFlow (`rupeeflow://pay?...` or configured HTTPS App Links), while external mobile browsers require deploying `hosting/payment-page/` to your HTTPS domain.

## Security limits

Links are unsigned payment instructions: validate recipient and amount independently. Opening a link or returning from a UPI app is not proof of payment. Configure verified App Links only after deploying a real assetlinks certificate association; the current manifest leaves verification disabled. Deploy updated static page validation alongside the Android build.
