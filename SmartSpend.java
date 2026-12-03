/*
 * SmartSpend: A Java-Based Personal Finance and Intelligent Savings Management System
 * CSA0903 - Programming in Java for Developers
 *
 * Modules (as in the presentation)
 *   1. Expense Tracking  : add / edit / delete income & expense, category, payment mode,
 *                          date-wise filtering, monthly history
 *   2. Budget & Savings  : category budgets, overspending alerts, savings goals with
 *                          progress %, monthly summary, spending trend, smart saving tips
 *
 * Architecture
 *   Web interface  ->  Request handlers (Input Handling)
 *                  ->  Repo (Data Retrieval: FileRepo or JdbcRepo/MySQL)
 *                  ->  Service functions (Data Processing: totals, budget check, tips)
 *                  ->  HTML pages (Output Generation)
 *
 * Run (JDK 17 or newer, no other dependency needed):
 *     java SmartSpend.java --demo
 *   then open  http://localhost:8080
 *
 * Optional MySQL storage (JDBC):  see the README section at the bottom of this file.
 */

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
public class SmartSpend {

    // ------------------------------------------------------------------ constants
    static final String[] EXPENSE_CATS = {
    "Food", "Groceries", "Travel", "Bills", "Shopping",
    "Health", "Education", "Entertainment", "Personal Transfer", "Others"
};

static final String[] INCOME_CATS = {
    "Salary", "Pocket Money", "Freelance", "Gift",
    "Cashback & Rewards", "Other Income"
};

static final String[] MODES = {"Cash", "UPI", "Card"};

    // ------------------------------------------------------------------ model
    record Txn(int id, LocalDate date, String type, String category, String mode, double amount, String note) {
        boolean isIncome() { return type.equals("income"); }
    }

    record Goal(int id, String name, double target, double saved) {
        double percent() { return target <= 0 ? 0 : Math.min(100, saved * 100 / target); }
        double remaining() { return Math.max(0, target - saved); }
    }

    record Alert(boolean over, String message) {}

    record Page(String title, String nav, String body) {}

    // ------------------------------------------------------------------ data layer
    /** Everything the application needs from storage. */
    interface Repo {
        List<Txn> transactions();
        void addTxn(Txn t);
        void updateTxn(Txn t);
        void deleteTxn(int id);

        Map<String, Double> budgets();
        void setBudget(String category, double limit);
        void deleteBudget(String category);

        List<Goal> goals();
        void addGoal(String name, double target, double saved);
        void addToGoal(int id, double amount);
        void deleteGoal(int id);
    }

    /** Default storage: simple tab-separated files in the "smartspend-data" folder. */
    static class FileRepo implements Repo {
        private final Path dir;
        private final List<Txn> txns = new ArrayList<>();
        private final Map<String, Double> budgets = new TreeMap<>();
        private final List<Goal> goals = new ArrayList<>();
        private int nextTxn = 1, nextGoal = 1;

        FileRepo(Path dir) {
            this.dir = dir;
            load();
        }

        private static String clean(String s) {
            return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
        }

        private void load() {
            try {
                Files.createDirectories(dir);
                Path t = dir.resolve("transactions.tsv");
                if (Files.exists(t)) {
                    for (String line : Files.readAllLines(t)) {
                        String[] p = line.split("\t", -1);
                        if (p.length < 7) continue;
                        int id = Integer.parseInt(p[0]);
                        txns.add(new Txn(id, LocalDate.parse(p[1]), p[2], p[3], p[4], Double.parseDouble(p[5]), p[6]));
                        nextTxn = Math.max(nextTxn, id + 1);
                    }
                }
                Path b = dir.resolve("budgets.tsv");
                if (Files.exists(b)) {
                    for (String line : Files.readAllLines(b)) {
                        String[] p = line.split("\t", -1);
                        if (p.length >= 2) budgets.put(p[0], Double.parseDouble(p[1]));
                    }
                }
                Path g = dir.resolve("goals.tsv");
                if (Files.exists(g)) {
                    for (String line : Files.readAllLines(g)) {
                        String[] p = line.split("\t", -1);
                        if (p.length < 4) continue;
                        int id = Integer.parseInt(p[0]);
                        goals.add(new Goal(id, p[1], Double.parseDouble(p[2]), Double.parseDouble(p[3])));
                        nextGoal = Math.max(nextGoal, id + 1);
                    }
                }
            } catch (IOException | RuntimeException e) {
                throw new RuntimeException("Could not read the data folder: " + e.getMessage(), e);
            }
        }

        private void save() {
            try {
                Files.write(dir.resolve("transactions.tsv"), txns.stream()
                        .map(x -> x.id() + "\t" + x.date() + "\t" + x.type() + "\t" + x.category() + "\t"
                                + x.mode() + "\t" + x.amount() + "\t" + clean(x.note())).toList());
                Files.write(dir.resolve("budgets.tsv"), budgets.entrySet().stream()
                        .map(e -> e.getKey() + "\t" + e.getValue()).toList());
                Files.write(dir.resolve("goals.tsv"), goals.stream()
                        .map(x -> x.id() + "\t" + clean(x.name()) + "\t" + x.target() + "\t" + x.saved()).toList());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        public List<Txn> transactions() { return List.copyOf(txns); }

        public void addTxn(Txn t) {
            txns.add(new Txn(nextTxn++, t.date(), t.type(), t.category(), t.mode(), t.amount(), t.note()));
            save();
        }

        public void updateTxn(Txn t) {
            for (int i = 0; i < txns.size(); i++) if (txns.get(i).id() == t.id()) txns.set(i, t);
            save();
        }

        public void deleteTxn(int id) {
            txns.removeIf(x -> x.id() == id);
            save();
        }

        public Map<String, Double> budgets() { return new TreeMap<>(budgets); }

        public void setBudget(String category, double limit) {
            budgets.put(category, limit);
            save();
        }

        public void deleteBudget(String category) {
            budgets.remove(category);
            save();
        }

        public List<Goal> goals() { return List.copyOf(goals); }

        public void addGoal(String name, double target, double saved) {
            goals.add(new Goal(nextGoal++, name, target, saved));
            save();
        }

        public void addToGoal(int id, double amount) {
            for (int i = 0; i < goals.size(); i++) {
                Goal g = goals.get(i);
                if (g.id() == id) goals.set(i, new Goal(id, g.name(), g.target(), g.saved() + amount));
            }
            save();
        }

        public void deleteGoal(int id) {
            goals.removeIf(g -> g.id() == id);
            save();
        }
    }

    /** Optional storage: MySQL through plain JDBC (needs the MySQL connector jar). */
    static class JdbcRepo implements Repo {
        private final String url, user, pass;

        JdbcRepo(String url, String user, String pass) {
            this.url = url;
            this.user = user;
            this.pass = pass;
            init();
        }

        private Connection conn() throws SQLException {
            return DriverManager.getConnection(url, user, pass);
        }

        private void init() {
            try (Connection c = conn(); Statement s = c.createStatement()) {
                s.execute("CREATE TABLE IF NOT EXISTS transactions ("
                        + "id INT AUTO_INCREMENT PRIMARY KEY, txn_date DATE NOT NULL, txn_type VARCHAR(10) NOT NULL, "
                        + "category VARCHAR(40) NOT NULL, pay_mode VARCHAR(10) NOT NULL, "
                        + "amount DECIMAL(12,2) NOT NULL, note VARCHAR(200) NOT NULL DEFAULT '')");
                s.execute("CREATE TABLE IF NOT EXISTS budgets ("
                        + "category VARCHAR(40) PRIMARY KEY, limit_amt DECIMAL(12,2) NOT NULL)");
                s.execute("CREATE TABLE IF NOT EXISTS goals ("
                        + "id INT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(80) NOT NULL, "
                        + "target DECIMAL(12,2) NOT NULL, saved DECIMAL(12,2) NOT NULL DEFAULT 0)");
            } catch (SQLException e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        }

        public List<Txn> transactions() {
            List<Txn> out = new ArrayList<>();
            try (Connection c = conn(); Statement s = c.createStatement();
                 ResultSet r = s.executeQuery("SELECT id, txn_date, txn_type, category, pay_mode, amount, note FROM transactions")) {
                while (r.next()) {
                    out.add(new Txn(r.getInt(1), r.getDate(2).toLocalDate(), r.getString(3), r.getString(4),
                            r.getString(5), r.getDouble(6), r.getString(7)));
                }
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
            return out;
        }

        public void addTxn(Txn t) {
            try (Connection c = conn(); PreparedStatement p = c.prepareStatement(
                    "INSERT INTO transactions (txn_date, txn_type, category, pay_mode, amount, note) VALUES (?,?,?,?,?,?)")) {
                p.setDate(1, java.sql.Date.valueOf(t.date()));
                p.setString(2, t.type());
                p.setString(3, t.category());
                p.setString(4, t.mode());
                p.setDouble(5, t.amount());
                p.setString(6, t.note());
                p.executeUpdate();
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }

        public void updateTxn(Txn t) {
            try (Connection c = conn(); PreparedStatement p = c.prepareStatement(
                    "UPDATE transactions SET txn_date=?, txn_type=?, category=?, pay_mode=?, amount=?, note=? WHERE id=?")) {
                p.setDate(1, java.sql.Date.valueOf(t.date()));
                p.setString(2, t.type());
                p.setString(3, t.category());
                p.setString(4, t.mode());
                p.setDouble(5, t.amount());
                p.setString(6, t.note());
                p.setInt(7, t.id());
                p.executeUpdate();
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }

        public void deleteTxn(int id) {
            run("DELETE FROM transactions WHERE id=?", id);
        }

        public Map<String, Double> budgets() {
            Map<String, Double> out = new TreeMap<>();
            try (Connection c = conn(); Statement s = c.createStatement();
                 ResultSet r = s.executeQuery("SELECT category, limit_amt FROM budgets")) {
                while (r.next()) out.put(r.getString(1), r.getDouble(2));
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
            return out;
        }

        public void setBudget(String category, double limit) {
            run("INSERT INTO budgets (category, limit_amt) VALUES (?, ?) ON DUPLICATE KEY UPDATE limit_amt = VALUES(limit_amt)",
                    category, limit);
        }

        public void deleteBudget(String category) {
            run("DELETE FROM budgets WHERE category=?", category);
        }

        public List<Goal> goals() {
            List<Goal> out = new ArrayList<>();
            try (Connection c = conn(); Statement s = c.createStatement();
                 ResultSet r = s.executeQuery("SELECT id, name, target, saved FROM goals")) {
                while (r.next()) out.add(new Goal(r.getInt(1), r.getString(2), r.getDouble(3), r.getDouble(4)));
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
            return out;
        }

        public void addGoal(String name, double target, double saved) {
            run("INSERT INTO goals (name, target, saved) VALUES (?,?,?)", name, target, saved);
        }

        public void addToGoal(int id, double amount) {
            run("UPDATE goals SET saved = saved + ? WHERE id=?", amount, id);
        }

        public void deleteGoal(int id) {
            run("DELETE FROM goals WHERE id=?", id);
        }

        private void run(String sql, Object... args) {
            try (Connection c = conn(); PreparedStatement p = c.prepareStatement(sql)) {
                for (int i = 0; i < args.length; i++) p.setObject(i + 1, args[i]);
                p.executeUpdate();
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }
    }

    static Repo repo;

    // ------------------------------------------------------------------ processing logic
    static List<Txn> inMonth(YearMonth m) {
        return repo.transactions().stream().filter(t -> YearMonth.from(t.date()).equals(m)).toList();
    }

    static double total(List<Txn> list, String type) {
        return list.stream().filter(t -> t.type().equals(type)).mapToDouble(Txn::amount).sum();
    }

    /** Expense totals per category, biggest first. */
    static Map<String, Double> spendByCategory(List<Txn> list) {
        Map<String, Double> m = new HashMap<>();
        for (Txn t : list) if (!t.isIncome()) m.merge(t.category(), t.amount(), Double::sum);
        return m.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, b) -> a, LinkedHashMap::new));
    }

    /** Budget check: over the limit = alert, 80% or more = warning. */
    static List<Alert> alerts(YearMonth m) {
        List<Alert> out = new ArrayList<>();
        Map<String, Double> spent = spendByCategory(inMonth(m));
        for (Map.Entry<String, Double> b : repo.budgets().entrySet()) {
            double s = spent.getOrDefault(b.getKey(), 0.0), limit = b.getValue();
            if (s > limit) {
                out.add(new Alert(true, "Overspending in " + b.getKey() + ": spent " + rs(s) + " against a budget of "
                        + rs(limit) + " (over by " + rs(s - limit) + ")."));
            } else if (limit > 0 && s >= 0.8 * limit) {
                out.add(new Alert(false, b.getKey() + " has used " + Math.round(s * 100 / limit) + "% of its budget ("
                        + rs(s) + " of " + rs(limit) + "). Only " + rs(limit - s) + " left."));
            }
        }
        for (Goal g : repo.goals()) {
            if (g.target() > 0 && g.saved() >= g.target()) {
                out.add(new Alert(false, "Savings goal reached: " + g.name() + " — congratulations!"));
            }
        }
        return out;
    }

    /** Simple rule-based saving suggestions. */
    static List<String> tips(YearMonth m) {
        List<String> t = new ArrayList<>();
        List<Txn> cur = inMonth(m);
        if (cur.isEmpty()) return List.of("Add some transactions for this month to receive personalised tips.");

        double inc = total(cur, "income"), exp = total(cur, "expense");
        Map<String, Double> cats = spendByCategory(cur);
        Map<String, Double> budgets = repo.budgets();

        for (Map.Entry<String, Double> b : budgets.entrySet()) {
            double s = cats.getOrDefault(b.getKey(), 0.0);
            if (s > b.getValue()) {
                t.add("You crossed your " + b.getKey() + " budget. Keeping " + b.getKey() + " under "
                        + rs(b.getValue() / 30) + " a day next month will keep you within " + rs(b.getValue()) + ".");
            }
        }
        if (inc > 0) {
            double rate = (inc - exp) * 100 / inc;
            if (exp > inc) {
                t.add("You spent more than you earned this month. Cut non-essential spending first (shopping, entertainment).");
            } else if (rate < 10) {
                t.add("Your savings rate is only " + Math.round(rate) + "%. Try to save at least 20% of income as soon as it arrives.");
            } else if (rate < 20) {
                t.add("You saved " + Math.round(rate) + "% of income. Pushing this to 20% would add " + rs(inc * 0.2 - (inc - exp)) + " a month.");
            } else {
                t.add("Good job, you saved " + Math.round(rate) + "% of income. Move part of it into a savings goal so it does not get spent.");
            }
        }
        if (exp > 0 && !cats.isEmpty()) {
            Map.Entry<String, Double> top = cats.entrySet().iterator().next();
            double share = top.getValue() * 100 / exp;
            if (share >= 35) {
                t.add(top.getKey() + " takes " + Math.round(share) + "% of your spending. Look for the easiest saving there.");
            }
            double wants = cats.getOrDefault("Shopping", 0.0) + cats.getOrDefault("Entertainment", 0.0);
            if (wants * 100 / exp >= 30) {
                t.add("Shopping and entertainment make up " + Math.round(wants * 100 / exp)
                        + "% of spending. A 24-hour wait before non-essential purchases helps.");
            }
        }
        double prevExp = total(inMonth(m.minusMonths(1)), "expense");
        if (prevExp > 0 && exp > prevExp * 1.1) {
            t.add("Spending is up " + Math.round((exp - prevExp) * 100 / prevExp) + "% compared with last month (" + rs(prevExp) + ").");
        }
        if (budgets.isEmpty()) {
            t.add("No budgets are set yet. Add category budgets to get overspending alerts.");
        }
        for (Goal g : repo.goals()) {
            if (g.remaining() > 0) {
                t.add("To finish \"" + g.name() + "\" in 6 months, set aside about " + rs(g.remaining() / 6) + " per month.");
                break;
            }
        }
        return t;
    }

    // ------------------------------------------------------------------ web server
    static int recategorizeExistingUpiTransactions() {
    int updated = 0;

    for (Txn t : repo.transactions()) {

        if (!"UPI".equalsIgnoreCase(t.mode())) {
            continue;
        }

        // Only update transactions that still have default categories.
        boolean defaultCategory =
                "Others".equalsIgnoreCase(t.category())
                || "Other Income".equalsIgnoreCase(t.category());

        if (!defaultCategory) {
            continue;
        }

        String newCategory = categorizeUpi(t.note(), t.type());

        if (!newCategory.equals(t.category())) {

            Txn updatedTxn = new Txn(
                    t.id(),
                    t.date(),
                    t.type(),
                    newCategory,
                    t.mode(),
                    t.amount(),
                    t.note()
            );

            repo.updateTxn(updatedTxn);
            updated++;
        }
    }

    return updated;
}
    public static void main(String[] args) throws Exception {
        boolean demo = false;
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8080"));
        for (String a : args) {
            if (a.equals("--demo")) demo = true;
            else if (a.startsWith("--port=")) port = Integer.parseInt(a.substring(7));
        }

        String dbUrl = System.getenv("SMARTSPEND_DB_URL");
        if (dbUrl != null && !dbUrl.isBlank()) {
            try {
                String user = System.getenv().getOrDefault("SMARTSPEND_DB_USER", "root");
                String pass = System.getenv().getOrDefault("SMARTSPEND_DB_PASS", "");
                repo = new JdbcRepo(dbUrl, user, pass);
                System.out.println("Storage: MySQL (" + dbUrl + ")");
            } catch (RuntimeException e) {
                System.out.println("MySQL not available (" + e.getMessage() + "). Using local files instead.");
            }
        }
        if (repo == null) {
            repo = new FileRepo(Path.of("smartspend-data"));
            System.out.println("Storage: local files in ./smartspend-data");
        }
        if (demo && repo.transactions().isEmpty()) seedDemoData();
        int recategorized = recategorizeExistingUpiTransactions();
System.out.println("Updated " + recategorized + " existing UPI transaction categories.");
        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        server.createContext("/", SmartSpend::handle);
        server.start();
        System.out.println("SmartSpend is running.  Open  http://localhost:" + port);
        System.out.println("Press Ctrl+C to stop.");
    }
static void handleCsvImport(HttpExchange ex) throws IOException {
    try {
        String contentType = ex.getRequestHeaders()
                .getFirst("Content-Type");

        if (contentType == null ||
                !contentType.toLowerCase(Locale.ROOT).contains("multipart/form-data")) {
            throw new IllegalArgumentException("Please upload a CSV or PDF file.");
        }

        String boundary = null;

        for (String part : contentType.split(";")) {
            part = part.trim();

            if (part.startsWith("boundary=")) {
                boundary = part.substring(9).replace("\"", "");
            }
        }

        if (boundary == null || boundary.isBlank()) {
            throw new IllegalArgumentException("Invalid upload format.");
        }

        byte[] data = ex.getRequestBody().readNBytes(2_000_001);

        if (data.length > 2_000_000) {
            throw new IllegalArgumentException("File size must be below 2 MB.");
        }

        String body = new String(data, StandardCharsets.ISO_8859_1);

        String[] parts = body.split(
                "--" + java.util.regex.Pattern.quote(boundary)
        );

        byte[] fileBytes = null;
        String filename = "";

        for (String part : parts) {
            if (part.contains("name=\"file\"")) {
                int start = part.indexOf("\r\n\r\n");

                if (start >= 0) {
                    String headers = part.substring(0, start);

                    java.util.regex.Matcher matcher =
                            java.util.regex.Pattern
                                    .compile("filename=\"([^\"]*)\"")
                                    .matcher(headers);

                    if (matcher.find()) {
                        filename = matcher.group(1);
                    }

                    start += 4;
                    int end = part.lastIndexOf("\r\n");

                    if (end > start) {
                        fileBytes = part.substring(start, end)
                                .getBytes(StandardCharsets.ISO_8859_1);
                    }
                }

                break;
            }
        }

        if (fileBytes == null || fileBytes.length == 0) {
            throw new IllegalArgumentException("No file was selected.");
        }

        String lowerFilename = filename.toLowerCase(Locale.ROOT);

        if (lowerFilename.endsWith(".csv")) {

            String csv = new String(
                    fileBytes,
                    StandardCharsets.UTF_8
            );

            String result = importUpiCsv(csv);

            redirect(ex, "/transactions?msg=" + enc(result));

        } else if (lowerFilename.endsWith(".pdf")) {

    String extractedText = extractPdfText(fileBytes);

    String result = importUpiPdf(extractedText);

    redirect(ex, "/transactions?msg=" + enc(result));

        } else {
            throw new IllegalArgumentException(
                    "Only CSV and PDF files are supported."
            );
        }

    } catch (IllegalArgumentException e) {
        redirect(ex, "/transactions?err=" + enc(e.getMessage()));

    } catch (IOException e) {
        redirect(ex, "/transactions?err=" +
                enc("Unable to read the uploaded file. Please check the PDF or CSV."));
    }
}
    static String extractPdfText(byte[] pdfBytes) throws IOException {
    try (PDDocument document = Loader.loadPDF(pdfBytes)) {

        if (document.isEncrypted()) {
            throw new IllegalArgumentException(
                "Password-protected PDFs are not supported."
            );
        }

        if (document.getNumberOfPages() == 0) {
            throw new IllegalArgumentException("The PDF is empty.");
        }

        PDFTextStripper stripper = new PDFTextStripper();
        String text = stripper.getText(document);

        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException(
                "No readable text found. Scanned PDFs are not supported yet."
            );
        }

        return text;
    }
}
    static List<List<String>> parseCsvRows(String csv) {
    List<List<String>> rows = new ArrayList<>();
    List<String> row = new ArrayList<>();
    StringBuilder field = new StringBuilder();
    boolean quoted = false;

    for (int i = 0; i < csv.length(); i++) {
        char c = csv.charAt(i);

        if (c == '"') {
            if (quoted && i + 1 < csv.length() && csv.charAt(i + 1) == '"') {
                field.append('"');
                i++;
            } else {
                quoted = !quoted;
            }
        } else if (c == ',' && !quoted) {
            row.add(field.toString().trim());
            field.setLength(0);
        } else if ((c == '\n' || c == '\r') && !quoted) {
            if (c == '\r' && i + 1 < csv.length() && csv.charAt(i + 1) == '\n') {
                i++;
            }

            row.add(field.toString().trim());
            field.setLength(0);

            if (row.stream().anyMatch(v -> !v.isBlank())) {
                rows.add(row);
            }

            row = new ArrayList<>();
        } else {
            field.append(c);
        }
    }

    row.add(field.toString().trim());

    if (row.stream().anyMatch(v -> !v.isBlank())) {
        rows.add(row);
    }

    return rows;
}

static String normalizeHeader(String value) {
    return value.toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]", "");
}

static int findColumn(List<String> headers, String... names) {
    for (int i = 0; i < headers.size(); i++) {
        String h = normalizeHeader(headers.get(i));

        for (String name : names) {
            if (h.equals(normalizeHeader(name))) {
                return i;
            }
        }
    }

    return -1;
}

static String cell(List<String> row, int index) {
    return index >= 0 && index < row.size()
            ? row.get(index).trim()
            : "";
}

static double parseAmount(String value) {
    String cleaned = value.replaceAll("[^0-9.]", "");

    if (cleaned.isBlank()) {
        return 0;
    }

    return Math.abs(Double.parseDouble(cleaned));
}

static LocalDate parseStatementDate(String value) {
    String[] formats = {
            "yyyy-MM-dd",
            "dd-MM-yyyy",
            "dd/MM/yyyy",
            "dd-MM-yy",
            "dd/MM/yy",
            "dd MMM yyyy",
            "dd-MMM-yyyy",
            "dd MMM, yyyy",
            "yyyy/MM/dd"
    };

    for (String format : formats) {
        try {
            return LocalDate.parse(
                    value.trim(),
                    java.time.format.DateTimeFormatter
                            .ofPattern(format, Locale.ENGLISH)
            );
        } catch (DateTimeException ignored) {
        }
    }

    throw new IllegalArgumentException("Unsupported transaction date: " + value);
}

static String categorizeUpi(String description, String type) {
    String text = description.toLowerCase(Locale.ROOT);

    if (type.equals("income")) {
        if (text.matches(".*(google pay rewards|cashback|cash back|reward).*")) {
            return "Cashback & Rewards";
        }

        if (text.contains("salary")) {
            return "Salary";
        }

        if (text.contains("gift")) {
            return "Gift";
        }

        return "Other Income";
    }

    if (text.matches(".*(swiggy|zomato|restaurant|cafe|food).*")) {
        return "Food";
    }

    if (text.matches(".*(grocery|groceries|supermarket|reliance fresh|dmart).*")) {
        return "Groceries";
    }

    if (text.matches(".*(uber|ola|rapido|petrol|fuel|metro|bus|railway).*")) {
        return "Travel";
    }

    if (text.matches(".*(electricity|water|mobile|recharge|broadband|bill).*")) {
        return "Bills";
    }

    if (text.matches(".*(amazon|flipkart|myntra|shopping).*")) {
        return "Shopping";
    }

    if (text.matches(".*(pharmacy|hospital|medical|clinic).*")) {
        return "Health";
    }

    if (text.matches(".*(college|school|course|books|education).*")) {
        return "Education";
    }

    if (text.matches(".*(movie|cinema|netflix|spotify).*")) {
        return "Entertainment";
    }

    if (text.startsWith("paid to ")) {
        return "Personal Transfer";
    }

    return "Others";
}

static String importUpiCsv(String csv) {
    List<List<String>> rows = parseCsvRows(csv);

    if (rows.size() < 2) {
        throw new IllegalArgumentException(
                "The CSV does not contain transaction rows."
        );
    }

    List<String> headers = rows.get(0);

    int dateCol = findColumn(headers,
            "Date", "Transaction Date", "Txn Date", "Value Date");

    int descriptionCol = findColumn(headers,
            "Narration", "Description", "Particulars", "Remarks", "Details");

    int debitCol = findColumn(headers,
            "Debit", "Withdrawal", "Withdrawals", "Dr", "Debit Amount");

    int creditCol = findColumn(headers,
            "Credit", "Deposit", "Deposits", "Cr", "Credit Amount");

    int amountCol = findColumn(headers,
            "Amount", "Transaction Amount");

    int typeCol = findColumn(headers,
            "Type", "Dr/Cr", "Transaction Type");

    int modeCol = findColumn(headers,
            "Mode", "Payment Mode", "Channel");

    if (dateCol < 0 || descriptionCol < 0 ||
            (debitCol < 0 && creditCol < 0 && amountCol < 0)) {
        throw new IllegalArgumentException(
                "Required CSV columns were not recognised."
        );
    }

    int imported = 0;
    int ignored = 0;
    int duplicates = 0;

    List<Txn> existing = repo.transactions();

    for (int i = 1; i < rows.size(); i++) {
        List<String> row = rows.get(i);

        try {
            String description = cell(row, descriptionCol);
            String mode = cell(row, modeCol);

            if (!description.toLowerCase(Locale.ROOT).contains("upi")
                    && !mode.toLowerCase(Locale.ROOT).contains("upi")) {
                ignored++;
                continue;
            }

            LocalDate date = parseStatementDate(cell(row, dateCol));

            double debit = debitCol >= 0
                    ? parseAmount(cell(row, debitCol)) : 0;

            double credit = creditCol >= 0
                    ? parseAmount(cell(row, creditCol)) : 0;

            double amount;
            String type;

            if (debit > 0) {
                amount = debit;
                type = "expense";
            } else if (credit > 0) {
                amount = credit;
                type = "income";
            } else if (amountCol >= 0) {
                String amountText = cell(row, amountCol);
                amount = parseAmount(amountText);

                String direction = cell(row, typeCol)
                        .toLowerCase(Locale.ROOT);

                if (amountText.startsWith("-")
                        || direction.contains("debit")
                        || direction.equals("dr")) {
                    type = "expense";
                } else if (direction.contains("credit")
                        || direction.equals("cr")) {
                    type = "income";
                } else {
                    ignored++;
                    continue;
                }
            } else {
                ignored++;
                continue;
            }

            if (amount <= 0) {
                ignored++;
                continue;
            }

            String category = categorizeUpi(description, type);

            boolean duplicate = existing.stream().anyMatch(t ->
                    t.date().equals(date)
                    && t.type().equals(type)
                    && t.mode().equalsIgnoreCase("UPI")
                    && Math.abs(t.amount() - amount) < 0.001
                    && t.note().equalsIgnoreCase(description)
            );

            if (duplicate) {
                duplicates++;
                continue;
            }

            repo.addTxn(new Txn(
                    0, date, type, category, "UPI", amount, description
            ));

            imported++;

        } catch (Exception e) {
            ignored++;
        }
    }

    return "Imported " + imported
            + " UPI transactions. Skipped " + duplicates
            + " possible duplicates. Ignored " + ignored + " rows.";
}
    static String importUpiPdf(String pdfText) {

    String[] lines = pdfText.split("\\R");

    int imported = 0;
    int ignored = 0;
    int duplicates = 0;

    List<Txn> existing = new ArrayList<>(repo.transactions());

    java.util.regex.Pattern datePattern =
            java.util.regex.Pattern.compile(
                    "^\\d{1,2}\\s+[A-Za-z]{3},\\s*\\d{4}$"
            );

    java.util.regex.Pattern amountPattern =
            java.util.regex.Pattern.compile(
                    "(?:₹|Rs\\.?\\s*)([\\d,]+(?:\\.\\d{1,2})?)",
                    java.util.regex.Pattern.CASE_INSENSITIVE
            );

    int i = 0;

    while (i < lines.length) {

        String line = lines[i].trim();

        if (!datePattern.matcher(line).matches()) {
            i++;
            continue;
        }

        try {

            LocalDate date = parseStatementDate(line);

            StringBuilder block = new StringBuilder();

            i++;

            while (i < lines.length &&
                    !datePattern.matcher(lines[i].trim()).matches()) {

                block.append(lines[i]).append("\n");
                i++;
            }

            String transaction = block.toString();

            String lower = transaction.toLowerCase(Locale.ROOT);

            String type;
            String description;

            if (lower.contains("received from")) {

                type = "income";

                int start = lower.indexOf("received from");

                description = transaction.substring(start)
                        .split("\\R")[0].trim();

            } else if (lower.contains("paid to")) {

                type = "expense";

                int start = lower.indexOf("paid to");

                description = transaction.substring(start)
                        .split("\\R")[0].trim();

            } else {
                ignored++;
                continue;
            }

            java.util.regex.Matcher amountMatcher =
                    amountPattern.matcher(transaction);

            double amount = 0;

            while (amountMatcher.find()) {
                amount = parseAmount(amountMatcher.group(1));
            }

            if (amount <= 0) {
    ignored++;
    continue;
}

final double transactionAmount = amount;

String category = categorizeUpi(description, type);

            boolean duplicate = existing.stream().anyMatch(t ->
                    t.date().equals(date)
                    && t.type().equals(type)
                    && t.mode().equalsIgnoreCase("UPI")
                    &&Math.abs(t.amount() - transactionAmount) < 0.001
                    && t.note().equalsIgnoreCase(description)
            );

            if (duplicate) {
                duplicates++;
                continue;
            }

            Txn newTxn = new Txn(
                    0,
                    date,
                    type,
                    category,
                    "UPI",
                    transactionAmount,
                    description
            );

            repo.addTxn(newTxn);
            existing.add(newTxn);

            imported++;

        } catch (Exception e) {
            ignored++;
        }
    }

    return "Imported " + imported
            + " Google Pay transactions. Skipped "
            + duplicates + " possible duplicates. Ignored "
            + ignored + " entries.";
}
    static void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        try {
            Map<String, String> q = parseForm(ex.getRequestURI().getRawQuery());
            if (ex.getRequestMethod().equals("POST")) {
    if (path.equals("/transactions/import")) {
        handleCsvImport(ex);
        return;
    }

    Map<String, String> f = parseForm(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                String home = path.startsWith("/budget") ? "/budget" : path.startsWith("/goals") ? "/goals" : "/transactions";
                try {
                    redirect(ex, doPost(path, f));
                } catch (IllegalArgumentException | DateTimeException e) {
                    redirect(ex, home + "?err=" + URLEncoder.encode(e.getMessage(), StandardCharsets.UTF_8));
                }
            } else {
                Page p = doGet(path, q);
                if (p == null) {
                    send(ex, 404, render(new Page("Not found", "", "<div class='card'><h2>Page not found</h2><p><a href='/'>Back to dashboard</a></p></div>"), null, null));
                } else {
                    send(ex, 200, render(p, q.get("msg"), q.get("err")));
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
            send(ex, 500, render(new Page("Error", "", "<div class='card'><h2>Something went wrong</h2><p>" + esc(String.valueOf(e.getMessage())) + "</p></div>"), null, null));
        }
    }

    static Page doGet(String path, Map<String, String> q) {
        return switch (path) {
            case "/" -> dashboard(q);
            case "/transactions" -> transactionsPage(q);
            case "/transactions/edit" -> editPage(q);
            case "/budget" -> budgetPage(q);
            case "/goals" -> goalsPage();
            case "/reports" -> reportsPage(q);
            default -> null;
        };
    }

    /** Input handling for every form. Returns the page to redirect to. */
    static String doPost(String path, Map<String, String> f) {
        switch (path) {
            case "/transactions/add" -> {
                repo.addTxn(parseTxn(f, 0));
                return "/transactions?msg=" + enc("Transaction added.");
            }
            case "/transactions/update" -> {
                repo.updateTxn(parseTxn(f, (int) number(req(f, "id"))));
                return "/transactions?msg=" + enc("Transaction updated.");
            }
            case "/transactions/delete" -> {
                repo.deleteTxn((int) number(req(f, "id")));
                return "/transactions?msg=" + enc("Transaction deleted.");
            }
            case "/budget/set" -> {
                String cat = req(f, "category");
                if (!List.of(EXPENSE_CATS).contains(cat)) throw new IllegalArgumentException("Unknown category.");
                repo.setBudget(cat, money(req(f, "limit")));
                return "/budget?msg=" + enc("Budget saved for " + cat + ".");
            }
            case "/budget/delete" -> {
                repo.deleteBudget(req(f, "category"));
                return "/budget?msg=" + enc("Budget removed.");
            }
            case "/goals/add" -> {
                String name = req(f, "name");
                if (name.length() > 80) throw new IllegalArgumentException("Goal name is too long.");
                double target = money(req(f, "target"));
                double saved = f.getOrDefault("saved", "").isBlank() ? 0 : Math.max(0, number(f.get("saved")));
                repo.addGoal(name, target, saved);
                return "/goals?msg=" + enc("Goal created.");
            }
            case "/goals/contribute" -> {
                repo.addToGoal((int) number(req(f, "id")), money(req(f, "amount")));
                return "/goals?msg=" + enc("Savings added to the goal.");
            }
            case "/goals/delete" -> {
                repo.deleteGoal((int) number(req(f, "id")));
                return "/goals?msg=" + enc("Goal deleted.");
            }
            default -> throw new IllegalArgumentException("Unknown action.");
        }
    }

    // ------------------------------------------------------------------ pages
    static Page dashboard(Map<String, String> q) {
        YearMonth m = month(q);
        List<Txn> cur = inMonth(m);
        double inc = total(cur, "income"), exp = total(cur, "expense"), sav = inc - exp;
        Map<String, Double> cats = spendByCategory(cur);
        Map<String, Double> budgets = repo.budgets();

        StringBuilder b = new StringBuilder();
        b.append(monthPicker("/", m));
        for (Alert a : alerts(m)) {
            b.append("<div class='alert ").append(a.over() ? "bad" : "warn").append("'>").append(esc(a.message())).append("</div>");
        }
        b.append("<div class='stats'>")
                .append(stat("Income", inc, "inc"))
                .append(stat("Expense", exp, "exp"))
                .append(stat("Savings", sav, "sav"))
                .append("</div>");

        b.append("<div class='grid2'><div class='card'><h2>Spending by category</h2>");
        if (cats.isEmpty()) b.append("<p class='muted'>No expenses recorded for this month.</p>");
        double max = cats.values().stream().mapToDouble(Double::doubleValue).max().orElse(1);
        for (Map.Entry<String, Double> e : cats.entrySet()) {
            Double limit = budgets.get(e.getKey());
            boolean over = limit != null && e.getValue() > limit;
            b.append("<div class='row'><div class='rowhead'><span>").append(esc(e.getKey())).append("</span><span>")
                    .append(rs(e.getValue()));
            if (limit != null) b.append(" <span class='muted'>/ ").append(rs(limit)).append("</span>");
            b.append("</span></div>").append(bar(e.getValue() * 100 / max, over ? "bad" : "")).append("</div>");
        }
        b.append("</div><div class='card'><h2>Savings goals</h2>");
        List<Goal> goals = repo.goals();
        if (goals.isEmpty()) b.append("<p class='muted'>No goals yet. <a href='/goals'>Create one</a>.</p>");
        for (Goal g : goals) {
            b.append("<div class='row'><div class='rowhead'><span>").append(esc(g.name())).append("</span><span>")
                    .append(Math.round(g.percent())).append("% saved</span></div>")
                    .append(bar(g.percent(), "good")).append("</div>");
        }
        b.append("</div></div>");

        b.append("<div class='card'><h2>Recent transactions</h2>");
        List<Txn> recent = cur.stream().sorted(newestFirst()).limit(5).toList();
        b.append(txnTable(recent, false));
        b.append("<p><a href='/transactions?month=").append(m).append("'>View all transactions for ").append(m).append("</a></p></div>");
        return new Page("Dashboard", "/", b.toString());
    }

    static Page transactionsPage(Map<String, String> q) {
        LocalDate from = optDate(q.get("from")), to = optDate(q.get("to"));
        YearMonth mo = optMonth(q.get("month"));
        if (mo != null && from == null && to == null) {
            from = mo.atDay(1);
            to = mo.atEndOfMonth();
        }
        String type = q.getOrDefault("type", ""), cat = q.getOrDefault("category", "");
        final LocalDate f = from, t = to;
        List<Txn> list = repo.transactions().stream()
                .filter(x -> f == null || !x.date().isBefore(f))
                .filter(x -> t == null || !x.date().isAfter(t))
                .filter(x -> type.isBlank() || x.type().equals(type))
                .filter(x -> cat.isBlank() || x.category().equals(cat))
                .sorted(newestFirst()).toList();

        StringBuilder b = new StringBuilder();
        b.append("<div class='card'><h2>Add transaction</h2>")
                .append(txnForm("/transactions/add", null, "Add"))
                .append("</div>");
        b.append("<div class='card'>")
         .append("<h2>Import UPI Transactions</h2>")
         .append("<p class='muted'>Upload your bank or UPI statement in CSV or PDF format.</p>")
         .append("<form method='post' action='/transactions/import' enctype='multipart/form-data'>")
         .append("<label>Select bank statement (CSV or PDF)</label>")
         .append("<input type='file' name='file' accept='.csv,.pdf,text/csv,application/pdf' required>")
         .append("<button type='submit'>Import Transactions</button>")
         .append("</form>")
         .append("</div>");
        b.append("<div class='card'><h2>Transaction history</h2>")
                .append("<form method='get' action='/transactions' class='filters'>")
                .append("<label>Month<input type='month' name='month' value='").append(mo == null ? "" : mo.toString()).append("'></label>")
                .append("<label>From<input type='date' name='from' value='").append(q.getOrDefault("from", "")).append("'></label>")
                .append("<label>To<input type='date' name='to' value='").append(q.getOrDefault("to", "")).append("'></label>")
                .append("<label>Type<select name='type'>")
                .append(opt("", "All", type)).append(opt("income", "Income", type)).append(opt("expense", "Expense", type))
                .append("</select></label><label>Category<select name='category'>").append(opt("", "All", cat));
        for (String c : EXPENSE_CATS) b.append(opt(c, c, cat));
        for (String c : INCOME_CATS) b.append(opt(c, c, cat));
        b.append("</select></label><button>Filter</button> <a class='btn ghost' href='/transactions'>Clear</a></form>");

        b.append(txnTable(list, true));
        b.append("<p class='muted'>").append(list.size()).append(" records &middot; Income ").append(rs(total(list, "income")))
                .append(" &middot; Expense ").append(rs(total(list, "expense"))).append("</p></div>");
        return new Page("Transactions", "/transactions", b.toString());
    }

    static Page editPage(Map<String, String> q) {
        int id;
        try {
            id = (int) number(q.getOrDefault("id", ""));
        } catch (IllegalArgumentException e) {
            return null;
        }
        Txn t = repo.transactions().stream().filter(x -> x.id() == id).findFirst().orElse(null);
        if (t == null) return null;
        String body = "<div class='card'><h2>Edit transaction</h2>" + txnForm("/transactions/update", t, "Save changes")
                + "<p><a href='/transactions'>Cancel</a></p></div>";
        return new Page("Edit transaction", "/transactions", body);
    }

    static Page budgetPage(Map<String, String> q) {
        YearMonth m = month(q);
        Map<String, Double> budgets = repo.budgets();
        Map<String, Double> spent = spendByCategory(inMonth(m));

        StringBuilder b = new StringBuilder(monthPicker("/budget", m));
        b.append("<div class='card'><h2>Set category budget</h2><form method='post' action='/budget/set' class='filters'>")
                .append("<label>Category<select name='category'>");
        for (String c : EXPENSE_CATS) b.append(opt(c, c, ""));
        b.append("</select></label><label>Monthly limit (Rs.)<input name='limit' type='number' min='1' step='0.01' required></label>")
                .append("<button>Save budget</button></form></div>");

        b.append("<div class='card'><h2>Budget vs actual (").append(m).append(")</h2>");
        if (budgets.isEmpty()) b.append("<p class='muted'>No budgets set yet.</p>");
        else {
            b.append("<div class='scroll'><table><tr><th>Category</th><th class='num'>Budget</th><th class='num'>Spent</th><th class='num'>Left</th><th style='width:30%'>Usage</th><th>Status</th><th></th></tr>");
            for (Map.Entry<String, Double> e : budgets.entrySet()) {
                double s = spent.getOrDefault(e.getKey(), 0.0), limit = e.getValue();
                double pct = limit <= 0 ? 0 : s * 100 / limit;
                String status = s > limit ? "<span class='tag expense'>Over budget</span>"
                        : pct >= 80 ? "<span class='tag warn'>Near limit</span>" : "<span class='tag income'>On track</span>";
                b.append("<tr><td>").append(esc(e.getKey())).append("</td><td class='num'>").append(rs(limit))
                        .append("</td><td class='num'>").append(rs(s)).append("</td><td class='num'>").append(rs(limit - s))
                        .append("</td><td>").append(bar(pct, s > limit ? "bad" : pct >= 80 ? "warnbar" : "good")).append("</td><td>")
                        .append(status).append("</td><td><form method='post' action='/budget/delete' class='inline'>")
                        .append("<input type='hidden' name='category' value='").append(esc(e.getKey())).append("'>")
                        .append("<button class='small danger'>Remove</button></form></td></tr>");
            }
            b.append("</table></div>");
        }
        b.append("</div>");
        return new Page("Budget", "/budget", b.toString());
    }

    static Page goalsPage() {
        StringBuilder b = new StringBuilder();
        b.append("<div class='card'><h2>New savings goal</h2><form method='post' action='/goals/add' class='filters'>")
                .append("<label>Goal name<input name='name' maxlength='80' placeholder='New laptop' required></label>")
                .append("<label>Target (Rs.)<input name='target' type='number' min='1' step='0.01' required></label>")
                .append("<label>Already saved (Rs.)<input name='saved' type='number' min='0' step='0.01' value='0'></label>")
                .append("<button>Create goal</button></form></div>");

        b.append("<div class='card'><h2>Your goals</h2>");
        List<Goal> goals = repo.goals();
        if (goals.isEmpty()) b.append("<p class='muted'>No goals yet.</p>");
        for (Goal g : goals) {
            b.append("<div class='goal'><div class='rowhead'><strong>").append(esc(g.name())).append("</strong><span>")
                    .append(rs(g.saved())).append(" of ").append(rs(g.target())).append(" &middot; ")
                    .append(Math.round(g.percent())).append("%</span></div>")
                    .append(bar(g.percent(), "good"))
                    .append("<div class='goalfoot'>");
            if (g.remaining() > 0) {
                b.append("<form method='post' action='/goals/contribute' class='inline'><input type='hidden' name='id' value='")
                        .append(g.id()).append("'><input name='amount' type='number' min='1' step='0.01' placeholder='Add savings' required> ")
                        .append("<button class='small'>Add</button></form><span class='muted'>").append(rs(g.remaining())).append(" to go</span>");
            } else {
                b.append("<span class='tag income'>Goal reached</span>");
            }
            b.append("<form method='post' action='/goals/delete' class='inline' onsubmit=\"return confirm('Delete this goal?')\">")
                    .append("<input type='hidden' name='id' value='").append(g.id()).append("'><button class='small danger'>Delete</button></form>")
                    .append("</div></div>");
        }
        b.append("</div>");
        return new Page("Goals", "/goals", b.toString());
    }

    static Page reportsPage(Map<String, String> q) {
        YearMonth m = month(q);
        List<Txn> cur = inMonth(m);
        double inc = total(cur, "income"), exp = total(cur, "expense");
        Map<String, Double> cats = spendByCategory(cur);
        Map<String, Double> budgets = repo.budgets();

        StringBuilder b = new StringBuilder(monthPicker("/reports", m));
        b.append("<div class='card'><h2>Monthly summary: ").append(m).append("</h2><div class='stats'>")
                .append(stat("Income", inc, "inc")).append(stat("Expense", exp, "exp")).append(stat("Savings", inc - exp, "sav"))
                .append("<div class='stat'><div class='muted'>Savings rate</div><div class='big'>")
                .append(inc > 0 ? Math.round((inc - exp) * 100 / inc) + "%" : "-").append("</div></div></div>");

        b.append("<h3>Category breakdown</h3>");
        if (cats.isEmpty()) b.append("<p class='muted'>No expenses recorded.</p>");
        else {
            b.append("<div class='scroll'><table><tr><th>Category</th><th class='num'>Spent</th><th class='num'>Share</th><th class='num'>Budget</th></tr>");
            for (Map.Entry<String, Double> e : cats.entrySet()) {
                Double limit = budgets.get(e.getKey());
                b.append("<tr><td>").append(esc(e.getKey())).append("</td><td class='num'>").append(rs(e.getValue()))
                        .append("</td><td class='num'>").append(exp > 0 ? Math.round(e.getValue() * 100 / exp) : 0).append("%</td><td class='num'>")
                        .append(limit == null ? "-" : rs(limit)).append("</td></tr>");
            }
            b.append("</table></div>");
        }
        b.append("</div>");

        // six-month spending trend
        b.append("<div class='card'><h2>Spending trend (last 6 months)</h2><div class='scroll'><table><tr><th>Month</th><th class='num'>Income</th><th class='num'>Expense</th><th class='num'>Savings</th><th style='width:35%'>Expense</th></tr>");
        double[] ex = new double[6];
        double maxEx = 1;
        for (int i = 0; i < 6; i++) {
            ex[i] = total(inMonth(m.minusMonths(5 - i)), "expense");
            maxEx = Math.max(maxEx, ex[i]);
        }
        for (int i = 0; i < 6; i++) {
            YearMonth mm = m.minusMonths(5 - i);
            double in = total(inMonth(mm), "income");
            b.append("<tr><td>").append(mm).append("</td><td class='num'>").append(rs(in)).append("</td><td class='num'>")
                    .append(rs(ex[i])).append("</td><td class='num'>").append(rs(in - ex[i])).append("</td><td>")
                    .append(bar(ex[i] * 100 / maxEx, "")).append("</td></tr>");
        }
        b.append("</table></div>");
        if (ex[4] > 0 && ex[5] > 0) {
            double change = (ex[5] - ex[4]) * 100 / ex[4];
            b.append("<p>Compared with last month, spending ").append(change >= 0 ? "increased" : "decreased").append(" by <strong>")
                    .append(Math.round(Math.abs(change))).append("%</strong>.</p>");
        }
        b.append("</div>");

        b.append("<div class='card'><h2>Smart saving tips</h2><ul class='tips'>");
        for (String tip : tips(m)) b.append("<li>").append(esc(tip)).append("</li>");
        b.append("</ul></div>");
        return new Page("Reports", "/reports", b.toString());
    }

    // ------------------------------------------------------------------ html helpers
    static String txnForm(String action, Txn t, String button) {
        String key = t == null ? "expense|Food" : t.type() + "|" + t.category();
        StringBuilder b = new StringBuilder("<form method='post' action='" + action + "' class='filters'>");
        if (t != null) b.append("<input type='hidden' name='id' value='").append(t.id()).append("'>");
        b.append("<label>Category<select name='cat'><optgroup label='Expense'>");
        for (String c : EXPENSE_CATS) b.append(opt("expense|" + c, c, key));
        b.append("</optgroup><optgroup label='Income'>");
        for (String c : INCOME_CATS) b.append(opt("income|" + c, c, key));
        b.append("</optgroup></select></label>")
                .append("<label>Date<input type='date' name='date' required value='").append(t == null ? LocalDate.now() : t.date()).append("'></label>")
                .append("<label>Amount (Rs.)<input type='number' name='amount' min='0.01' step='0.01' required value='")
                .append(t == null ? "" : String.valueOf(t.amount())).append("'></label>")
                .append("<label>Payment mode<select name='mode'>");
        for (String md : MODES) b.append(opt(md, md, t == null ? "UPI" : t.mode()));
        b.append("</select></label><label>Note<input name='note' maxlength='120' placeholder='optional' value='")
                .append(t == null ? "" : esc(t.note())).append("'></label><button>").append(button).append("</button></form>");
        return b.toString();
    }

    static String txnTable(List<Txn> list, boolean actions) {
        if (list.isEmpty()) return "<p class='muted'>No transactions found.</p>";
        StringBuilder b = new StringBuilder("<div class='scroll'><table><tr><th>Date</th><th>Type</th><th>Category</th><th>Mode</th><th>Note</th><th class='num'>Amount</th>");
        if (actions) b.append("<th></th>");
        b.append("</tr>");
        for (Txn t : list) {
            b.append("<tr><td>").append(t.date()).append("</td><td><span class='tag ").append(t.type()).append("'>").append(t.type())
                    .append("</span></td><td>").append(esc(t.category())).append("</td><td>").append(esc(t.mode()))
                    .append("</td><td>").append(esc(t.note())).append("</td><td class='num ").append(t.isIncome() ? "inc" : "exp").append("'>")
                    .append(t.isIncome() ? "+" : "-").append(rs(t.amount())).append("</td>");
            if (actions) {
                b.append("<td class='actions'><a class='btn small' href='/transactions/edit?id=").append(t.id()).append("'>Edit</a> ")
                        .append("<form method='post' action='/transactions/delete' class='inline' onsubmit=\"return confirm('Delete this transaction?')\">")
                        .append("<input type='hidden' name='id' value='").append(t.id()).append("'><button class='small danger'>Delete</button></form></td>");
            }
            b.append("</tr>");
        }
        return b.append("</table></div>").toString();
    }

    static String stat(String label, double value, String cls) {
        return "<div class='stat " + cls + "'><div class='muted'>" + label + "</div><div class='big'>" + rs(value) + "</div></div>";
    }

    static String bar(double pct, String cls) {
        double w = Math.max(0, Math.min(100, pct));
        return "<div class='bar'><span class='fill " + cls + "' style='width:" + String.format(Locale.US, "%.1f", w) + "%'></span></div>";
    }

    static String monthPicker(String action, YearMonth m) {
        return "<form method='get' action='" + action + "' class='filters month'><label>Month<input type='month' name='month' value='" + m
                + "'></label><button>Show</button></form>";
    }

    static String opt(String value, String label, String selected) {
        return "<option value='" + esc(value) + "'" + (value.equals(selected) ? " selected" : "") + ">" + esc(label) + "</option>";
    }

    static String render(Page p, String msg, String err) {
        String[][] nav = {
                {"/", "▦", "Dashboard"},
                {"/transactions", "↔", "Transactions"},
                {"/budget", "◫", "Budgets"},
                {"/goals", "◎", "Savings Goals"},
                {"/reports", "▥", "Reports"}
        };
        StringBuilder b = new StringBuilder("<!DOCTYPE html><html lang='en'><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width, initial-scale=1'><meta name='theme-color' content='#111827'>"
                + "<title>" + esc(p.title()) + " - SmartSpend</title>"
                + "<link rel='preconnect' href='https://fonts.googleapis.com'>"
                + "<link rel='preconnect' href='https://fonts.gstatic.com' crossorigin>"
                + "<link href='https://fonts.googleapis.com/css2?family=Plus+Jakarta+Sans:wght@400;500;600;700;800&family=Outfit:wght@500;600;700;800&display=swap' rel='stylesheet'>"
                + "<style>" + CSS + "</style></head><body>"
                + "<aside class='sidebar'><a class='brand' href='/'><span class='brand-mark'>₹</span>"
                + "<span>SmartSpend<small>SAVE · GROW · THRIVE</small></span></a>"
                + "<div class='nav-label'>WORKSPACE</div><nav>");
        for (String[] n : nav) {
            b.append("<a href='").append(n[0]).append("'")
                    .append(n[0].equals(p.nav()) ? " class='active'" : "")
                    .append("><span class='nav-icon'>").append(n[1]).append("</span><span>")
                    .append(n[2]).append("</span></a>");
        }
        b.append("</nav><div class='sidebar-bottom'><div class='side-note-icon'>✦</div>"
                + "<strong>Make every rupee count.</strong><p>Small steps today. Stronger savings tomorrow.</p>"
                + "</div><div class='profile'><div class='avatar'>S</div><div><strong>My finances</strong>"
                + "<small>Personal workspace</small></div></div></aside>"
                + "<main><div class='topbar'><div><div class='eyebrow'>YOUR FINANCIAL OVERVIEW</div>"
                + "<h1>").append(esc(p.title())).append("</h1></div>"
                + "<div class='topbar-right'><details class='notification-menu'><summary aria-label='Notifications'>"
                + "<span class='bell-icon'>♢</span><span class='notification-count'>" + alerts(YearMonth.now()).size() + "</span></summary>"
                + "<div class='notification-panel'><strong>Notifications</strong>");
        List<Alert> notices = alerts(YearMonth.now());
        if (notices.isEmpty()) b.append("<p class='muted'>You're all caught up. No alerts right now.</p>");
        for (Alert a : notices) b.append("<div class='notification-item " + (a.over() ? "bad" : "warn") + "'>")
                .append(a.over() ? "⚠ " : "✦ ").append(esc(a.message())).append("</div>");
        b.append("</div></details><span class='secure-pill'><i></i> Your private workspace</span>"
                + "<span class='today'>").append(LocalDate.now()).append("</span></div></div>");
        if (msg != null && !msg.isBlank()) b.append("<div class='alert ok'>✓ &nbsp;").append(esc(msg)).append("</div>");
        if (err != null && !err.isBlank()) b.append("<div class='alert bad'>! &nbsp;").append(esc(err)).append("</div>");
        return b.append(p.body()).append("<footer>SmartSpend <span>·</span> Spend wisely. Save smartly.</footer></main></body></html>").toString();
    }

    static final String CSS = """
            :root{--ink:#172033;--muted:#8791a5;--purple:#7357e8;--purple2:#8e79f4;--green:#16a477;--red:#e15d70;--amber:#d99a28;--bg:#f5f6fb;--line:#edf0f5;--sidebar:#151b2c}
            *{box-sizing:border-box}
            body{margin:0;background:var(--bg);color:var(--ink);font-family:'Plus Jakarta Sans',Segoe UI,Arial,sans-serif;min-height:100vh}
            .sidebar{position:fixed;inset:0 auto 0 0;width:252px;background:var(--sidebar);color:#fff;padding:28px 18px 18px;display:flex;flex-direction:column;z-index:5;box-shadow:8px 0 30px rgba(24,30,52,.06)}
            .brand{display:flex;align-items:center;gap:12px;color:#fff;text-decoration:none;padding:0 10px 34px;font:800 20px 'Outfit',sans-serif;letter-spacing:-.7px}
            .brand-mark{position:relative;width:42px;height:42px;border-radius:14px;background:linear-gradient(145deg,#a5f0d0,#39b98c);color:#123f35;display:grid;place-items:center;font:800 23px 'Outfit',sans-serif;box-shadow:0 7px 18px #39b98c44}.brand-mark:after{content:'↗';position:absolute;right:-4px;bottom:-4px;width:17px;height:17px;border:2px solid var(--sidebar);border-radius:50%;background:#765be8;color:#fff;font:800 10px 'Plus Jakarta Sans',sans-serif;display:grid;place-items:center}
            .brand small{display:block;color:#929bb1;font:600 9px 'Plus Jakarta Sans',sans-serif;letter-spacing:1.8px;margin-top:3px}
            .nav-label{font-size:10px;font-weight:700;letter-spacing:1.6px;color:#737e98;padding:0 13px 12px}
            nav{display:flex;flex-direction:column;gap:7px}
            nav a{display:flex;align-items:center;gap:13px;padding:12px 13px;border-radius:11px;color:#aab2c5;text-decoration:none;font-size:14px;font-weight:600;transition:.2s}
            nav a:hover{background:#ffffff0d;color:#fff}nav a.active{background:linear-gradient(100deg,#765be8,#6448d4);color:#fff;box-shadow:0 8px 20px #674bd455}
            .nav-icon{width:22px;text-align:center;font-size:18px}
            .sidebar-bottom{margin-top:auto;background:linear-gradient(145deg,#272342,#222b43);border:1px solid #ffffff12;border-radius:15px;padding:16px;margin-bottom:18px}
            .side-note-icon{color:#b9aaff;font-size:21px;margin-bottom:9px}.sidebar-bottom strong{font:700 13px 'Outfit',sans-serif}
            .sidebar-bottom p{color:#9da7bc;font-size:11px;line-height:1.55;margin:6px 0 0}
            .profile{display:flex;align-items:center;gap:10px;border-top:1px solid #ffffff18;padding:17px 6px 0}
            .avatar{width:34px;height:34px;border-radius:50%;background:#dcd5ff;color:#5941c2;display:grid;place-items:center;font-weight:800}
            .profile strong,.profile small{display:block}.profile strong{font-size:12px}.profile small{font-size:10px;color:#8d97ad;margin-top:3px}
            main{margin-left:252px;max-width:1500px;padding:34px 42px 24px;min-height:100vh}
            .topbar{display:flex;align-items:center;justify-content:space-between;gap:20px;margin-bottom:26px}
            .eyebrow{font-size:10px;letter-spacing:1.7px;color:var(--muted);font-weight:700;margin-bottom:7px}
            h1{font:800 29px 'Outfit',sans-serif;letter-spacing:-1px;margin:0;color:#192238}
            .topbar-right{display:flex;align-items:center;gap:18px}.notification-menu{position:relative}.notification-menu summary{list-style:none;cursor:pointer;position:relative;width:40px;height:40px;border-radius:12px;background:#fff;border:1px solid var(--line);display:grid;place-items:center;color:#5141a8}.notification-menu summary::-webkit-details-marker{display:none}.bell-icon{font-size:23px;line-height:1}.notification-count{position:absolute;right:-5px;top:-5px;min-width:18px;height:18px;padding:0 4px;border-radius:20px;background:#e15d70;color:#fff;font-size:10px;font-weight:800;display:grid;place-items:center;border:2px solid var(--bg)}.notification-panel{position:absolute;right:0;top:48px;width:min(340px,85vw);max-height:380px;overflow:auto;background:#fff;border:1px solid var(--line);border-radius:14px;padding:16px;box-shadow:0 16px 45px #17203322;z-index:20}.notification-panel>strong{display:block;font:700 14px 'Outfit',sans-serif;margin-bottom:12px}.notification-item{padding:11px;border-radius:9px;font-size:11px;line-height:1.5;margin:8px 0}.notification-item.bad{background:#fff0f2;color:#b6384c}.notification-item.warn{background:#fff8e8;color:#94660d}.secure-pill{font-size:11px;color:#68748a;background:#fff;border:1px solid var(--line);padding:9px 12px;border-radius:30px}
            .secure-pill i{display:inline-block;width:7px;height:7px;border-radius:50%;background:#21b789;margin-right:6px}.today{font-size:12px;color:#7e8799}
            h2{font:700 16px 'Outfit',sans-serif;color:#202a40;margin:0 0 17px}h3{font:700 14px 'Outfit',sans-serif;margin:20px 0 10px}
            .card{background:#fff;border:1px solid #edf0f5;border-radius:17px;padding:23px;margin-bottom:18px;box-shadow:0 5px 22px rgba(31,42,75,.035)}
            .grid2{display:grid;grid-template-columns:1fr 1fr;gap:18px}@media(max-width:1000px){.grid2{grid-template-columns:1fr}}
            .stats{display:grid;grid-template-columns:repeat(auto-fit,minmax(190px,1fr));gap:16px;margin-bottom:19px}
            .stat{position:relative;overflow:hidden;background:#fff;border:1px solid #edf0f5;border-radius:17px;padding:20px 21px;box-shadow:0 5px 22px rgba(31,42,75,.035)}
            .stat:after{content:'';position:absolute;width:90px;height:90px;border-radius:50%;right:-28px;top:-33px;background:#eeeaff;opacity:.8}
            .stat.inc:after{background:#e3f8f0}.stat.exp:after{background:#ffe9ed}.stat.sav:after{background:#eeeaff}
            .stat .muted{font-size:12px;font-weight:600;letter-spacing:.2px}.big{font:800 25px 'Outfit',sans-serif;margin-top:10px;letter-spacing:-.8px}
            .stat.inc .big{color:var(--green)}.stat.exp .big{color:var(--red)}.stat.sav .big{color:var(--purple)}
            .card .stats{margin-bottom:0}.muted{color:var(--muted);font-size:13px}
            .filters{display:flex;flex-wrap:wrap;gap:13px;align-items:flex-end;margin-bottom:13px}.filters.month{margin-bottom:17px}
            label{display:flex;flex-direction:column;font-size:11px;color:#7d879a;font-weight:600;gap:7px}
            input,select{padding:11px 12px;border:1px solid #e4e8f0;border-radius:9px;font:13px 'Plus Jakarta Sans',sans-serif;background:#fbfcfe;color:#202a40;outline:none;transition:.2s}
            input:focus,select:focus{border-color:#a998f5;box-shadow:0 0 0 3px #8067eb18}
            button,.btn{background:linear-gradient(110deg,#795ee9,#6549d5);color:#fff;border:0;border-radius:9px;padding:11px 17px;font:600 12px 'Plus Jakarta Sans',sans-serif;cursor:pointer;text-decoration:none;display:inline-block;box-shadow:0 4px 10px #7157df22}
            button:hover,.btn:hover{filter:brightness(1.06);transform:translateY(-1px)}.btn.ghost{background:#f0edff;color:#654bd1;box-shadow:none}
            .small{padding:7px 11px;font-size:11px}.danger{background:#fff0f2;color:#cf465b;box-shadow:none}
            form.inline{display:inline}.scroll{overflow-x:auto}
            table{width:100%;border-collapse:collapse;font-size:12px;min-width:560px}
            th,td{text-align:left;padding:13px 10px;border-bottom:1px solid #f0f2f7;vertical-align:middle}
            th{color:#929bad;font-weight:700;font-size:10px;text-transform:uppercase;letter-spacing:.8px}
            tr:last-child td{border-bottom:0}tbody tr:hover,table tr:hover td{background:#fcfbff}
            .num{text-align:right;white-space:nowrap}td.inc{color:var(--green);font-weight:700}td.exp{color:var(--red);font-weight:700}
            .actions{white-space:nowrap;text-align:right}.tag{padding:5px 9px;border-radius:20px;font-size:10px;font-weight:700;background:#f0eff7}
            .tag.income{background:#e4f8f0;color:#16835f}.tag.expense{background:#fff0f2;color:#cf465b}.tag.warn{background:#fff5df;color:#a87512}
            .bar{background:#f0eff7;border-radius:20px;height:8px;overflow:hidden}.fill{display:block;height:100%;background:linear-gradient(90deg,#9b86f7,#7054e3);border-radius:20px}
            .fill.good{background:linear-gradient(90deg,#65d6ad,#18a477)}.fill.bad{background:linear-gradient(90deg,#f49aa7,#df566b)}.fill.warnbar{background:#e5ad45}
            .row,.goal{margin-bottom:19px}.rowhead{display:flex;justify-content:space-between;margin-bottom:9px;font-size:12px;gap:8px}
            .goalfoot{display:flex;gap:12px;align-items:center;margin-top:11px;flex-wrap:wrap}.goalfoot input{width:130px}
            .alert{padding:12px 15px;border-radius:11px;margin-bottom:13px;font-size:12px;border:1px solid}
            .alert.ok{background:#e9f9f2;border-color:#c9efdf;color:#147b58}.alert.bad{background:#fff0f2;border-color:#f7cbd2;color:#b6384c}
            .alert.warn{background:#fff8e8;border-color:#f5e5b8;color:#94660d}
            .tips{padding-left:19px}.tips li{margin-bottom:11px;line-height:1.6;font-size:13px;color:#59657a}
            footer{text-align:center;color:#a0a8b7;font-size:10px;padding:18px 0 4px}footer span{padding:0 5px;color:#c2b8f5}
            @media(max-width:760px){.sidebar{width:72px;padding:20px 9px}.brand{padding:0 6px 28px}.brand>span:last-child,.nav-label,.sidebar-bottom,.profile>div:last-child,nav a>span:last-child{display:none}
            .brand-mark{width:43px;height:43px}.sidebar nav a{justify-content:center;padding:13px 8px}.nav-icon{font-size:20px}
            main{margin-left:72px;padding:25px 16px}.topbar{align-items:flex-start}.topbar-right{display:none}h1{font-size:24px}.card{padding:17px}.stats{grid-template-columns:1fr 1fr;gap:10px}.stat{padding:15px}.big{font-size:19px}}
            @media(max-width:430px){.stats{grid-template-columns:1fr}.filters>*{width:100%}.filters input,.filters select{width:100%}}
            """;

    // ------------------------------------------------------------------ small utilities
    static Comparator<Txn> newestFirst() {
        return Comparator.comparing(Txn::date).thenComparingInt(Txn::id).reversed();
    }

    static YearMonth month(Map<String, String> q) {
        YearMonth m = optMonth(q.get("month"));
        return m == null ? YearMonth.now() : m;
    }

    static YearMonth optMonth(String s) {
        try {
            return s == null || s.isBlank() ? null : YearMonth.parse(s);
        } catch (DateTimeException e) {
            return null;
        }
    }

    static LocalDate optDate(String s) {
        try {
            return s == null || s.isBlank() ? null : LocalDate.parse(s);
        } catch (DateTimeException e) {
            return null;
        }
    }

    static Txn parseTxn(Map<String, String> f, int id) {
        String[] k = req(f, "cat").split("\\|", 2);
        if (k.length != 2 || !(k[0].equals("income") || k[0].equals("expense"))) throw new IllegalArgumentException("Invalid category.");
        String mode = req(f, "mode");
        if (!List.of(MODES).contains(mode)) throw new IllegalArgumentException("Invalid payment mode.");
        String note = f.getOrDefault("note", "").trim();
        if (note.length() > 120) note = note.substring(0, 120);
        return new Txn(id, LocalDate.parse(req(f, "date")), k[0], k[1], mode, money(req(f, "amount")), note);
    }

    static String req(Map<String, String> f, String key) {
        String v = f.get(key);
        if (v == null || v.isBlank()) throw new IllegalArgumentException("Please fill in: " + key + ".");
        return v.trim();
    }

    static double number(String s) {
        try {
            double d = Double.parseDouble(s.trim());
            if (Double.isNaN(d) || Double.isInfinite(d)) throw new NumberFormatException();
            return d;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid number: " + s);
        }
    }

    /** A positive amount, rounded to paise. */
    static double money(String s) {
        double d = number(s);
        if (d <= 0 || d > 1_000_000_000) throw new IllegalArgumentException("Amount must be greater than 0.");
        return Math.round(d * 100) / 100.0;
    }

    static String rs(double v) {
        String s = Math.abs(v - Math.rint(v)) < 0.005 ? String.format(Locale.US, "Rs. %,.0f", Math.abs(v))
                : String.format(Locale.US, "Rs. %,.2f", Math.abs(v));
        return v < -0.004 ? "-" + s : s;
    }

    static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    static Map<String, String> parseForm(String raw) {
        Map<String, String> m = new HashMap<>();
        if (raw == null || raw.isBlank()) return m;
        for (String pair : raw.split("&")) {
            int i = pair.indexOf('=');
            String k = i < 0 ? pair : pair.substring(0, i), v = i < 0 ? "" : pair.substring(i + 1);
            m.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return m;
    }

   static void send(HttpExchange ex, int code, String html) throws IOException {
    byte[] data = html.getBytes(StandardCharsets.UTF_8);

    ex.getResponseHeaders().set(
        "Content-Type", "text/html; charset=utf-8"
    );

    if ("HEAD".equalsIgnoreCase(ex.getRequestMethod())) {
        ex.getResponseHeaders().set(
            "Content-Length", String.valueOf(data.length)
        );
        ex.sendResponseHeaders(code, -1);
        ex.close();
        return;
    }

    ex.sendResponseHeaders(code, data.length);
    ex.getResponseBody().write(data);
    ex.close();
}

    static void redirect(HttpExchange ex, String to) throws IOException {
        ex.getResponseHeaders().set("Location", to);
        ex.sendResponseHeaders(303, -1);
        ex.close();
    }

    // ------------------------------------------------------------------ demo data (matches the slide 8 dashboard)
    static void seedDemoData() {
        YearMonth m = YearMonth.now();
        // current month: income 45,000, expense 28,500, savings 16,500
        add(m, 1, "income", "Salary", "UPI", 45000, "Monthly salary");
        add(m, 2, "expense", "Bills", "UPI", 6000, "Rent share");
        add(m, 3, "expense", "Food", "UPI", 2500, "Groceries");
        add(m, 5, "expense", "Travel", "Cash", 1500, "Bus pass");
        add(m, 7, "expense", "Shopping", "Card", 3000, "Clothes");
        add(m, 9, "expense", "Bills", "UPI", 2000, "Electricity and internet");
        add(m, 12, "expense", "Food", "Cash", 3200, "Eating out");
        add(m, 15, "expense", "Others", "Cash", 2500, "Miscellaneous");
        add(m, 18, "expense", "Travel", "UPI", 2500, "Weekend trip");
        add(m, 20, "expense", "Bills", "UPI", 1000, "Mobile recharge");
        add(m, 22, "expense", "Shopping", "Card", 2000, "Books and stationery");
        add(m, 24, "expense", "Food", "UPI", 2300, "Groceries");
        // two earlier months for the trend report
        YearMonth p1 = m.minusMonths(1), p2 = m.minusMonths(2);
        add(p1, 1, "income", "Salary", "UPI", 45000, "Monthly salary");
        add(p1, 4, "expense", "Food", "UPI", 7200, "Food");
        add(p1, 6, "expense", "Travel", "Cash", 3500, "Travel");
        add(p1, 8, "expense", "Bills", "UPI", 9000, "Bills");
        add(p1, 14, "expense", "Shopping", "Card", 3000, "Shopping");
        add(p1, 20, "expense", "Others", "Cash", 2000, "Others");
        add(p2, 1, "income", "Salary", "UPI", 45000, "Monthly salary");
        add(p2, 10, "income", "Freelance", "UPI", 3000, "Small project");
        add(p2, 4, "expense", "Food", "UPI", 7800, "Food");
        add(p2, 6, "expense", "Travel", "Cash", 5000, "Travel");
        add(p2, 8, "expense", "Bills", "UPI", 8800, "Bills");
        add(p2, 14, "expense", "Shopping", "Card", 6500, "Shopping");
        add(p2, 20, "expense", "Others", "Cash", 3000, "Others");

        repo.setBudget("Food", 7500);
        repo.setBudget("Travel", 5000);
        repo.setBudget("Bills", 9500);
        repo.setBudget("Shopping", 6000);
        repo.setBudget("Others", 3000);
        repo.addGoal("New laptop", 60000, 39000);
        repo.addGoal("Emergency fund", 50000, 12000);
    }

    static void add(YearMonth m, int day, String type, String cat, String mode, double amt, String note) {
        repo.addTxn(new Txn(0, m.atDay(Math.min(day, m.lengthOfMonth())), type, cat, mode, amt, note));
    }
}

/*
 * ----------------------------------------------------------------------------
 * OPTIONAL: use MySQL through JDBC (as shown in the architecture diagram)
 * ----------------------------------------------------------------------------
 * 1. In MySQL create an empty database:      CREATE DATABASE smartspend;
 *    (the tables are created automatically when the program starts)
 * 2. Download the MySQL Connector/J jar (mysql-connector-j-8.x.jar) into this folder.
 * 3. Set these environment variables, then start with the jar on the class path:
 *
 *    Windows (PowerShell)
 *      $env:SMARTSPEND_DB_URL  = "jdbc:mysql://localhost:3306/smartspend"
 *      $env:SMARTSPEND_DB_USER = "root"
 *      $env:SMARTSPEND_DB_PASS = "your_password"
 *      java -cp mysql-connector-j-8.4.0.jar SmartSpend.java --demo
 *
 *    macOS / Linux
 *      export SMARTSPEND_DB_URL=jdbc:mysql://localhost:3306/smartspend
 *      export SMARTSPEND_DB_USER=root
 *      export SMARTSPEND_DB_PASS=your_password
 *      java -cp mysql-connector-j-8.4.0.jar SmartSpend.java --demo
 *
 * If MySQL cannot be reached the program prints a message and falls back to local files.
 */
