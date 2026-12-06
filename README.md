# BudgetPilot

Local-first personal finance, debt payoff optimizer, after-tax paycheck & rent affordability simulator, real-time spending regression engine, Gemini AI voice coach, and Android real-time purchase alert hub.

Zero external Python or Node packages required — runs on built-in **Python 3.9+ and SQLite**.

## Run Locally on Mac

```bash
cd /Users/justin/.gemini/antigravity/scratch/budget-pilot
python3 app.py
```

Then open:
- **Mac:** `http://127.0.0.1:8765`
- **Android (same Wi-Fi):** `http://<your-mac-lan-ip>:8765` (printed on startup and shown in the **Android & Keys** tab; tap Chrome menu → **Add to Home Screen** to install as a PWA).

## Features Included

1. **After-Tax Paycheck Estimator (2026 US Federal + All 50 States + DC + FICA):** Supports annual salary or hourly wages, weekly/biweekly/semi-monthly/monthly pay schedules, 401(k) pre-tax vs. Section 125 health/HSA deductions, and local/city tax.
2. **Debt-Aware Rent Affordability Simulator:** Computes *Debt-Crusher*, *Balanced Safe*, and *Hard Ceiling* rent tiers factoring in real debt minimums and essentials—plus an interactive slider showing how rent affects your debt-free date.
3. **Debt Payoff Engine:** Compares **Minimums Only** vs. **Debt Avalanche (lowest interest)** vs. **Debt Snowball (fastest wins)** with an interactive extra-payment slider and SVG trajectory curves.
4. **Real-Time Regression & Cash-Flow Optimizer:** Pure-Python ridge-regularized **Multiple Linear Regression** detects daily burn baseline, spending drift, weekend (Fri–Sun) lift, and post-payday spending spikes, paired with per-category cumulative OLS end-of-month projections linked directly to your Debt Avalanche timeline.
5. **Gemini AI Coach (Chat + Two-Way Speech) & Daily Summaries:** Grounded in your live SQLite database with microphone voice input (`SpeechRecognition`), spoken replies (`speechSynthesis`), and scheduled daily briefings. Works in transparent Local Fallback mode until you add your Gemini API key in **Android & Keys** (or `.env`).
6. **Android Real-Time Purchase Alerts & Capture:**
   - **Outbound Push Alerts:** Uses the free open-source **ntfy** Android app (`ntfy.sh`) to push immediate budget-aware feedback after every purchase.
   - **Inbound Real-Time Capture:** Includes a tokenized webhook (`/api/webhook/transaction`) with a built-in parser for Android **MacroDroid / Tasker** notifications from Google Wallet and banking apps.

## Run Tests

```bash
python3 -m unittest discover -s tests -v
```
