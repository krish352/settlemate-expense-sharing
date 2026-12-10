package com.expensesplitter;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.Locale;
import java.util.UUID;

/** A dependency-free, persistent expense sharing and settlement application. */
public final class ExpenseSplitter {
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private final Scanner input = new Scanner(System.in);
    private final Path dataFile;
    private final List<ExpenseGroup> groups;

    private ExpenseSplitter(Path dataFile) throws IOException {
        this.dataFile = dataFile;
        this.groups = Store.load(dataFile);
    }

    public static void main(String[] args) {
        Path path = args.length > 0 ? Path.of(args[0]) : Path.of(System.getProperty("user.home"), ".expense-splitter", "data.bin");
        try {
            new ExpenseSplitter(path).run();
        } catch (IOException e) {
            System.err.println("Could not open data file: " + e.getMessage());
            System.exit(1);
        }
    }

    private void run() {
        System.out.println("\n=== SettleMate | Expense Sharing ===");
        System.out.println("Data is saved locally to " + dataFile.toAbsolutePath());
        boolean running = true;
        while (running) {
            System.out.println("\n1. Create group   2. List groups   3. Open group   4. Exit");
            switch (ask("Choose: ")) {
                case "1" -> createGroup();
                case "2" -> listGroups();
                case "3" -> openGroup();
                case "4" -> running = false;
                default -> System.out.println("Choose 1, 2, 3, or 4.");
            }
        }
        save();
        System.out.println("Saved. See you next time!");
    }

    private void createGroup() {
        String name = askNonBlank("Group name: ");
        ExpenseGroup group = new ExpenseGroup(UUID.randomUUID().toString(), name);
        groups.add(group);
        save();
        System.out.println("Created group: " + name);
    }

    private void listGroups() {
        if (groups.isEmpty()) { System.out.println("No groups yet. Create one first."); return; }
        for (int i = 0; i < groups.size(); i++) {
            ExpenseGroup g = groups.get(i);
            System.out.printf("%d. %s (%d members, %d expenses)%n", i + 1, g.name, g.members.size(), g.expenses.size());
        }
    }

    private void openGroup() {
        if (groups.isEmpty()) { System.out.println("Create a group first."); return; }
        listGroups();
        int n = askInt("Group number: ", 1, groups.size());
        groupMenu(groups.get(n - 1));
    }

    private void groupMenu(ExpenseGroup group) {
        boolean open = true;
        while (open) {
            System.out.println("\n--- " + group.name + " ---");
            System.out.println("1. Members  2. Add member  3. Add expense  4. Expenses");
            System.out.println("5. Balances  6. Settlement suggestions  7. Record repayment  8. Back");
            switch (ask("Choose: ")) {
                case "1" -> listMembers(group);
                case "2" -> addMember(group);
                case "3" -> addExpense(group);
                case "4" -> listExpenses(group);
                case "5" -> showBalances(group);
                case "6" -> suggestSettlements(group);
                case "7" -> recordRepayment(group);
                case "8" -> open = false;
                default -> System.out.println("Choose a number from 1 to 8.");
            }
        }
    }

    private void listMembers(ExpenseGroup group) {
        if (group.members.isEmpty()) { System.out.println("No members yet."); return; }
        for (int i = 0; i < group.members.size(); i++) System.out.printf("%d. %s%n", i + 1, group.members.get(i).name);
    }

    private void addMember(ExpenseGroup group) {
        String name = askNonBlank("Member name: ");
        if (group.members.stream().anyMatch(m -> m.name.equalsIgnoreCase(name))) {
            System.out.println("A member with that name already exists in this group."); return;
        }
        group.members.add(new Member(UUID.randomUUID().toString(), name));
        save();
        System.out.println("Added " + name + ".");
    }

    private void addExpense(ExpenseGroup group) {
        if (group.members.size() < 2) { System.out.println("Add at least two members before recording a shared expense."); return; }
        String description = askNonBlank("Description: ");
        listMembers(group);
        Member payer = group.members.get(askInt("Paid by (member number): ", 1, group.members.size()) - 1);
        long total = askMoney("Total amount: ");
        System.out.println("Split: 1. Equally among everyone  2. Choose people  3. Enter exact shares");
        String choice = ask("Choose: ");
        Map<String, Long> shares = switch (choice) {
            case "1" -> equalShares(group.members, total);
            case "2" -> chosenEqualShares(group, total);
            case "3" -> exactShares(group, total);
            default -> null;
        };
        if (shares == null || shares.isEmpty()) { System.out.println("Expense not added."); return; }
        long sum = shares.values().stream().mapToLong(Long::longValue).sum();
        if (sum != total) { System.out.println("Shares must add up to " + money(total) + ". Expense not added."); return; }
        group.expenses.add(new Expense(description, payer.id, total, shares, LocalDateTime.now().format(WHEN)));
        save();
        System.out.println("Expense added and saved.");
    }

    private Map<String, Long> chosenEqualShares(ExpenseGroup group, long total) {
        System.out.println("Enter member numbers who share this expense, separated by spaces:");
        listMembers(group);
        String[] parts = ask("Members: ").trim().split("\\s+");
        List<Member> selected = new ArrayList<>();
        try {
            for (String part : parts) {
                int ix = Integer.parseInt(part) - 1;
                if (ix < 0 || ix >= group.members.size()) throw new IllegalArgumentException();
                Member m = group.members.get(ix);
                if (selected.stream().anyMatch(s -> s.id.equals(m.id))) throw new IllegalArgumentException();
                selected.add(m);
            }
        } catch (IllegalArgumentException e) { System.out.println("Invalid or duplicate member number."); return null; }
        return equalShares(selected, total);
    }

    private Map<String, Long> exactShares(ExpenseGroup group, long total) {
        Map<String, Long> result = new LinkedHashMap<>();
        System.out.println("Enter each member's share; enter 0 for anyone who is not included.");
        for (Member m : group.members) {
            long amount = askShareMoney(m.name + " share: ");
            if (amount > 0) result.put(m.id, amount);
        }
        long sum = result.values().stream().mapToLong(Long::longValue).sum();
        System.out.println("Entered shares total " + money(sum) + " (expense total " + money(total) + ").");
        return result;
    }

    private Map<String, Long> equalShares(List<Member> members, long total) {
        Map<String, Long> result = new LinkedHashMap<>();
        long base = total / members.size();
        long remainder = total % members.size();
        for (int i = 0; i < members.size(); i++) result.put(members.get(i).id, base + (i < remainder ? 1 : 0));
        return result;
    }

    private void listExpenses(ExpenseGroup group) {
        if (group.expenses.isEmpty() && group.payments.isEmpty()) { System.out.println("No activity yet."); return; }
        for (Expense e : group.expenses) {
            System.out.printf("%s | %s | %s paid %s | split among %d%n", e.when, e.description,
                    memberName(group, e.paidBy), money(e.total), e.shares.size());
        }
        for (Payment p : group.payments) {
            System.out.printf("%s | Repayment | %s paid %s to %s%n", p.when, memberName(group, p.from), money(p.amount), memberName(group, p.to));
        }
    }

    private void showBalances(ExpenseGroup group) {
        if (group.members.isEmpty()) { System.out.println("Add members first."); return; }
        Map<String, Long> net = balances(group);
        System.out.println("Positive means this person should receive money; negative means they owe money.");
        for (Member m : group.members) System.out.printf("%-20s %s%n", m.name, money(net.getOrDefault(m.id, 0L)));
    }

    private void suggestSettlements(ExpenseGroup group) {
        List<Transfer> transfers = settle(balances(group));
        if (transfers.isEmpty()) { System.out.println("Everyone is settled up."); return; }
        System.out.println("Suggested repayments (these are suggestions; record them separately after payment):");
        for (Transfer t : transfers) System.out.printf("%s pays %s %s%n", memberName(group, t.from), memberName(group, t.to), money(t.amount));
    }

    private void recordRepayment(ExpenseGroup group) {
        if (group.members.size() < 2) { System.out.println("Add at least two members first."); return; }
        listMembers(group);
        Member from = group.members.get(askInt("Paid by (member number): ", 1, group.members.size()) - 1);
        Member to = group.members.get(askInt("Paid to (member number): ", 1, group.members.size()) - 1);
        if (from.id.equals(to.id)) { System.out.println("A member cannot repay themselves."); return; }
        long amount = askMoney("Amount: ");
        group.payments.add(new Payment(from.id, to.id, amount, LocalDateTime.now().format(WHEN)));
        save();
        System.out.println("Repayment recorded and balances updated.");
    }

    private Map<String, Long> balances(ExpenseGroup group) {
        Map<String, Long> net = new LinkedHashMap<>();
        for (Member m : group.members) net.put(m.id, 0L);
        for (Expense e : group.expenses) {
            net.merge(e.paidBy, e.total, Long::sum);
            for (var share : e.shares.entrySet()) net.merge(share.getKey(), -share.getValue(), Long::sum);
        }
        for (Payment p : group.payments) {
            net.merge(p.from, p.amount, Long::sum);
            net.merge(p.to, -p.amount, Long::sum);
        }
        return net;
    }

    private List<Transfer> settle(Map<String, Long> balances) {
        List<Balance> creditors = new ArrayList<>(), debtors = new ArrayList<>();
        balances.forEach((id, amount) -> {
            if (amount > 0) creditors.add(new Balance(id, amount));
            if (amount < 0) debtors.add(new Balance(id, -amount));
        });
        creditors.sort(Comparator.comparingLong(Balance::amount).reversed());
        debtors.sort(Comparator.comparingLong(Balance::amount).reversed());
        List<Transfer> result = new ArrayList<>();
        int c = 0, d = 0;
        while (c < creditors.size() && d < debtors.size()) {
            Balance creditor = creditors.get(c), debtor = debtors.get(d);
            long amount = Math.min(creditor.amount, debtor.amount);
            if (amount > 0) result.add(new Transfer(debtor.id, creditor.id, amount));
            creditors.set(c, new Balance(creditor.id, creditor.amount - amount));
            debtors.set(d, new Balance(debtor.id, debtor.amount - amount));
            if (creditor.amount == amount) c++;
            if (debtor.amount == amount) d++;
        }
        return result;
    }

    private String memberName(ExpenseGroup group, String id) {
        return group.members.stream().filter(m -> m.id.equals(id)).map(m -> m.name).findFirst().orElse("Unknown member");
    }

    private long askMoney(String prompt) {
        while (true) {
            String raw = ask(prompt).trim();
            try {
                BigDecimal amount = new BigDecimal(raw).setScale(2, RoundingMode.UNNECESSARY);
                long cents = amount.movePointRight(2).longValueExact();
                if (cents <= 0) throw new ArithmeticException();
                return cents;
            } catch (NumberFormatException | ArithmeticException e) { System.out.println("Enter a positive amount with at most two decimal places (for example 125.50)."); }
        }
    }

    private long askShareMoney(String prompt) {
        while (true) {
            String raw = ask(prompt).trim();
            try {
                BigDecimal amount = new BigDecimal(raw).setScale(2, RoundingMode.UNNECESSARY);
                long cents = amount.movePointRight(2).longValueExact();
                if (cents < 0) throw new ArithmeticException();
                return cents;
            } catch (NumberFormatException | ArithmeticException e) { System.out.println("Enter zero or a positive amount with at most two decimal places."); }
        }
    }

    private int askInt(String prompt, int min, int max) {
        while (true) {
            try { int n = Integer.parseInt(ask(prompt).trim()); if (n >= min && n <= max) return n; }
            catch (NumberFormatException ignored) { }
            System.out.printf("Enter a number from %d to %d.%n", min, max);
        }
    }

    private String askNonBlank(String prompt) {
        while (true) { String value = ask(prompt).trim(); if (!value.isEmpty()) return value; System.out.println("This value cannot be blank."); }
    }

    private String ask(String prompt) { System.out.print(prompt); return input.nextLine(); }
    private String money(long cents) { return String.format(Locale.ROOT, "%.2f", cents / 100.0); }

    private void save() {
        try { Store.save(dataFile, groups); }
        catch (IOException e) { System.err.println("Could not save data: " + e.getMessage()); }
    }

    private record Member(String id, String name) { }
    private record Expense(String description, String paidBy, long total, Map<String, Long> shares, String when) { }
    private record Payment(String from, String to, long amount, String when) { }
    private record Balance(String id, long amount) { }
    private record Transfer(String from, String to, long amount) { }

    private static final class ExpenseGroup {
        final String id;
        final String name;
        final List<Member> members = new ArrayList<>();
        final List<Expense> expenses = new ArrayList<>();
        final List<Payment> payments = new ArrayList<>();
        ExpenseGroup(String id, String name) { this.id = id; this.name = name; }
    }

    /** Versioned binary store: writes to a temp file and atomically replaces the data file. */
    private static final class Store {
        private static final int MAGIC = 0x45585053;
        private static final int VERSION = 1;
        private static final int MAX_ITEMS = 1_000_000;

        static List<ExpenseGroup> load(Path path) throws IOException {
            if (!Files.exists(path)) return new ArrayList<>();
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
                if (in.readInt() != MAGIC) throw new IOException("Unrecognized data file format.");
                int version = in.readInt();
                if (version != VERSION) throw new IOException("Unsupported data file version: " + version);
                int count = count(in.readInt());
                List<ExpenseGroup> groups = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    ExpenseGroup g = new ExpenseGroup(in.readUTF(), in.readUTF());
                    int members = count(in.readInt());
                    for (int j = 0; j < members; j++) g.members.add(new Member(in.readUTF(), in.readUTF()));
                    int expenses = count(in.readInt());
                    for (int j = 0; j < expenses; j++) {
                        String description = in.readUTF(), payer = in.readUTF(); long total = in.readLong(); String when = in.readUTF();
                        int shares = count(in.readInt()); Map<String, Long> split = new LinkedHashMap<>();
                        for (int k = 0; k < shares; k++) split.put(in.readUTF(), in.readLong());
                        g.expenses.add(new Expense(description, payer, total, split, when));
                    }
                    int payments = count(in.readInt());
                    for (int j = 0; j < payments; j++) g.payments.add(new Payment(in.readUTF(), in.readUTF(), in.readLong(), in.readUTF()));
                    groups.add(g);
                }
                return groups;
            } catch (IOException e) { throw new IOException("Unable to read " + path + ": " + e.getMessage(), e); }
        }

        static void save(Path path, List<ExpenseGroup> groups) throws IOException {
            Path absolute = path.toAbsolutePath();
            Files.createDirectories(absolute.getParent());
            Path temp = absolute.resolveSibling(absolute.getFileName() + ".tmp");
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                out.writeInt(MAGIC); out.writeInt(VERSION); out.writeInt(groups.size());
                for (ExpenseGroup g : groups) {
                    out.writeUTF(g.id); out.writeUTF(g.name); out.writeInt(g.members.size());
                    for (Member m : g.members) { out.writeUTF(m.id); out.writeUTF(m.name); }
                    out.writeInt(g.expenses.size());
                    for (Expense e : g.expenses) {
                        out.writeUTF(e.description); out.writeUTF(e.paidBy); out.writeLong(e.total); out.writeUTF(e.when); out.writeInt(e.shares.size());
                        for (var share : e.shares.entrySet()) { out.writeUTF(share.getKey()); out.writeLong(share.getValue()); }
                    }
                    out.writeInt(g.payments.size());
                    for (Payment p : g.payments) { out.writeUTF(p.from); out.writeUTF(p.to); out.writeLong(p.amount); out.writeUTF(p.when); }
                }
            }
            try { Files.move(temp, absolute, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE); }
            catch (java.nio.file.AtomicMoveNotSupportedException e) { Files.move(temp, absolute, java.nio.file.StandardCopyOption.REPLACE_EXISTING); }
        }

        private static int count(int n) throws IOException {
            if (n < 0 || n > MAX_ITEMS) throw new IOException("Invalid item count in data file.");
            return n;
        }
    }
}
