# SettleMate — Expense Sharing & Settlement

A dependency-free Core Java command-line app for tracking shared group expenses and calculating who owes whom. It uses exact integer cents for money, saves data between runs, supports unequal splits, and suggests a small set of repayments to settle a group's balance.

## Features

- Create multiple groups and add members
- Record who paid and split expenses equally, among selected members, or by exact shares
- View expense history and each member's net balance
- Generate simplified repayment suggestions
- Record repayments and recalculate balances
- Persist data locally using a versioned binary format and atomic file replacement
- Validate user input and avoid floating point arithmetic for stored money
- No third-party dependencies or frameworks

## Requirements

- JDK 17 or newer
- Windows, macOS, or Linux terminal

## Run

From the project root, compile and launch:

```bash
javac -d out src/main/java/com/expensesplitter/ExpenseSplitter.java
java -cp out com.expensesplitter.ExpenseSplitter
```

The app stores data at `~/.expense-splitter/data.bin` by default. To choose a different data file, pass its path:

```bash
java -cp out com.expensesplitter.ExpenseSplitter ./my-expenses.bin
```

On Windows PowerShell, the same commands work with `;` in place of `:` only if adding a classpath entry; the launch command above has no classpath separator.

## Example workflow

1. Create a group such as `Goa Trip`.
2. Add the people in the group.
3. Add expenses with an assigned payer and choose an equal, selected-member, or exact split.
4. Open **Balances** to see who should pay or receive money.
5. Open **Settlement suggestions** to calculate proposed transfers.
6. Once a payment happens, record it under **Record repayment**.

## Data and design notes

The store contains group, member, expense, split, and repayment records. It writes a temporary file first and then replaces the prior data file, reducing the chance of a partial write. Amounts are kept as integer cents, and equal splits assign any leftover cents deterministically to the first members in the group's member list.

Settlement suggestions use a greedy creditor/debtor matching algorithm. This produces valid transfers with at most `creditors + debtors - 1` transfers; it is not intended as a globally optimized solver for every possible preference or transaction fee.

## Limitations

- This is a local single-user application; the binary data file is not encrypted or synchronized.
- The app is a terminal program, with no web or mobile interface.
- Back up the data file before making manual changes; it is an application-owned binary format.

## Project structure

```text
src/main/java/com/expensesplitter/ExpenseSplitter.java
```
