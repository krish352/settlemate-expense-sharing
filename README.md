# SettleMate

SettleMate is a shared-expense website backed by a dependency-free Core Java service. Create groups, add people, log expenses, split by equal shares or exact amounts, and record suggested repayments. Amounts are stored as integer cents to avoid floating-point money errors.

## Features

- Responsive browser interface for desktop and mobile
- Multiple groups, people, expenses, and repayment history
- Equal, selected-member, and exact-amount splits
- Live group balances and simplified repayment suggestions
- Currency display preference (INR, USD, EUR, GBP, CAD, AUD)
- Local persistent storage with atomic writes
- Optional shared-password access gate for a private deployment
- Built-in Java HTTP server; no framework or runtime library dependencies

## Run the website locally

Install JDK 17 or newer. On Windows, double-click `run-website.bat`, keep its window open, and visit [http://localhost:8080](http://localhost:8080).

Or start it from the project root:

```bash
javac --add-modules jdk.httpserver -d out src/main/java/com/expensesplitter/ExpenseSplitter.java src/main/java/com/expensesplitter/WebApp.java
java --add-modules jdk.httpserver -cp out com.expensesplitter.WebApp
```

Then open [http://localhost:8080](http://localhost:8080). The website saves to `~/.expense-splitter/data.bin` by default. To choose another file:

```powershell
$env:DATA_FILE = (Join-Path (Get-Location) 'settlemate.bin')
java --add-modules jdk.httpserver -cp out com.expensesplitter.WebApp
```

The earlier terminal version is still available:

```bash
java -cp out com.expensesplitter.ExpenseSplitter
```

## Local container run

```bash
docker build -t settlemate .
docker run --rm -p 8080:8080 -e APP_PASSWORD='use-a-long-private-password' -v settlemate-data:/data settlemate
```

Open [http://localhost:8080](http://localhost:8080). The container requires an app password, and the named volume keeps data between container restarts.

## Free deployment on Railway

The Dockerfile runs the Java website and listens on Railway's `PORT`. For the Free plan, create one service from this repository and:

1. Select the Dockerfile build.
2. Attach the plan's included volume at `/data` so `settlemate.bin` survives service restarts.
3. Set `APP_PASSWORD` to a private password of at least 12 characters. The application refuses to start without it in the deployment container.
4. Keep the service on the Free plan and do not upgrade it. Railway's current Free plan includes $1 of monthly usage, a single 0.5 GB volume, and sleeps idle services; the service stops when it runs out of included usage. No credit card is required for the Free plan. See [Railway's Free plan](https://docs.railway.com/pricing/free-plan).

Free hosting is suitable for a portfolio demo and light personal use, not a guaranteed always-on service. The first visit after idle time can take a while to wake the service. The app uses one shared password, not separate user accounts; share the password only with people who should see and edit this group's expense data.

## Data safety

Local data is written to the path in `DATA_FILE`. Railway's service filesystem is temporary, so configure the persistent volume before recording real expenses. Back up `settlemate.bin` periodically. The data file contains names and expense history and is not encrypted; the shared app password protects the web interface, not the file itself.

## Project structure

```text
src/main/java/com/expensesplitter/ExpenseSplitter.java  # Domain logic, persistence, CLI
src/main/java/com/expensesplitter/WebApp.java           # Java HTTP and JSON API
src/main/resources/web/index.html                       # Browser interface
src/main/resources/web/styles.css                       # Responsive styling
src/main/resources/web/app.js                           # Browser interactions
Dockerfile                                               # Container build for deployment
```
