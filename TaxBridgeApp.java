import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.swing.*;
import javax.swing.border.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.print.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Pattern;

public class TaxBridgeApp {

    // --- DYNAMIC THEME PALETTE (Light matches creatinf, Dark Mode toggle supported) ---
    static boolean darkMode = false;
    static Color BG_SIDEBAR, BG_MAIN, BG_WELL, BG_CARD, BG_SEGMENT, BG_INPUT;
    static Color BORDER_LINE, TEXT_MAIN, TEXT_MUTED, TEXT_FAINT;
    static final Color BLUE_PRIMARY  = new Color(37, 99, 235);
    static final Color BLUE_HOVER    = new Color(29, 78, 216);
    static final Color TEAL_BADGE    = new Color(6, 78, 59);
    static final Color PILL_GREEN_BG = new Color(220, 252, 231);
    static final Color PILL_GREEN_FG = new Color(22, 101, 52);
    static final Color PILL_AMBER_BG = new Color(254, 243, 199);
    static final Color PILL_AMBER_FG = new Color(146, 64, 14);
    static final Color PILL_RED_BG   = new Color(254, 226, 226);
    static final Color PILL_RED_FG   = new Color(153, 27, 27);
    static final Color PILL_BLUE_BG  = new Color(219, 234, 254);
    static final Color PILL_BLUE_FG  = new Color(30, 64, 175);

    static void applyPalette() {
        if (!darkMode) {
            BG_SIDEBAR  = new Color(249, 250, 251);
            BG_MAIN     = Color.WHITE;
            BG_WELL     = new Color(243, 244, 246);
            BG_CARD     = Color.WHITE;
            BG_SEGMENT  = new Color(243, 244, 246);
            BG_INPUT    = Color.WHITE;
            BORDER_LINE = new Color(229, 231, 235);
            TEXT_MAIN   = new Color(17, 24, 39);
            TEXT_MUTED  = new Color(107, 114, 128);
            TEXT_FAINT  = new Color(156, 163, 175);
        } else {
            BG_SIDEBAR  = new Color(17, 24, 39);
            BG_MAIN     = new Color(15, 23, 42);
            BG_WELL     = new Color(10, 15, 28);
            BG_CARD     = new Color(30, 41, 59);
            BG_SEGMENT  = new Color(30, 41, 59);
            BG_INPUT    = new Color(15, 23, 42);
            BORDER_LINE = new Color(51, 65, 85);
            TEXT_MAIN   = new Color(248, 250, 252);
            TEXT_MUTED  = new Color(148, 163, 184);
            TEXT_FAINT  = new Color(100, 116, 139);
        }
    }

    // --- PERSISTENCE FILES ---
    private static final Path LEDGER_FILE    = Paths.get("eis_ledger.db");
    private static final Path PRODUCTS_FILE  = Paths.get("eis_products.db");
    private static final Path PURCHASES_FILE = Paths.get("eis_purchases.db");
    private static final Path CONFIG_FILE    = Paths.get("eis_config.properties");
    private static final Properties config   = new Properties();

    // --- DOMAIN MODELS ---
    enum TaxCategory {
        STANDARD_17_5("17.5%", "A", 0.175),
        ZERO_RATED("0%", "B", 0.0),
        EXEMPT("Exempt", "E", 0.0);

        final String shortLabel, mraRateId;
        final double rate;
        TaxCategory(String s, String id, double r) { shortLabel = s; mraRateId = id; rate = r; }
        @Override public String toString() { return shortLabel; }
    }

    enum DocType { INVOICE, QUOTE }
    enum SyncStatus { DRAFT, QUOTE, VALIDATED, QUEUED_OFFLINE }
    enum PayStatus { PAID, PARTIAL, UNPAID }

    static class Product {
        String code, name;
        double costPrice, sellPrice;
        int stockQty, reorderLevel;
        TaxCategory tax;

        Product(String code, String name, double cost, double sell, int qty, int reorder, TaxCategory tax) {
            this.code = code; this.name = name; this.costPrice = cost; this.sellPrice = sell;
            this.stockQty = qty; this.reorderLevel = reorder; this.tax = tax;
        }
    }

    static class Purchase {
        String id, date, supplierName, supplierTin, supplierFiscalRef, description, category;
        double subtotal, vatAmount, total;
        boolean eisVerified;
    }

    static class LineItem {
        String productCode, name;
        int qty;
        double costPrice, unitPrice;
        TaxCategory tax;

        LineItem(String code, String name, int qty, double cost, double price, TaxCategory tax) {
            this.productCode = code; this.name = name; this.qty = qty;
            this.costPrice = cost; this.unitPrice = price; this.tax = tax;
        }
        double lineSub()  { return qty * unitPrice; }
        double lineVat()  { return lineSub() * tax.rate; }
        double lineCost() { return qty * costPrice; }
    }

    static class Invoice {
        String localId, issueDate, dueDate, isoTimestamp, buyerName, buyerTin, paymentMethod;
        DocType docType = DocType.INVOICE;
        List<LineItem> items = new ArrayList<>();
        double discountAmount, subtotal, vatAmount, grandTotal, amountPaid, totalCogs;
        SyncStatus status = SyncStatus.DRAFT;
        PayStatus payStatus = PayStatus.PAID;
        String fiscalRef = "DRAFT-PREVIEW";
        String qrPayload = "https://eis-portal.mra.mw/verify?draft=true";
        String offlineSig = "";

        void recalculate() {
            subtotal = 0; vatAmount = 0; totalCogs = 0;
            for (LineItem it : items) {
                subtotal += it.lineSub();
                vatAmount += it.lineVat();
                totalCogs += it.lineCost();
            }
            grandTotal = Math.max(0, (subtotal + vatAmount) - discountAmount);
            if (amountPaid >= grandTotal - 0.01 && grandTotal > 0) {
                amountPaid = grandTotal;
                payStatus = PayStatus.PAID;
            } else if (amountPaid > 0.01) {
                payStatus = PayStatus.PARTIAL;
            } else {
                payStatus = PayStatus.UNPAID;
            }
        }

        double balanceDue() { return Math.max(0, grandTotal - amountPaid); }

        String toMraJsonPayload() {
            String sellerTin = config.getProperty("sellerTin", "30001234");
            String siteId    = config.getProperty("siteId", "SITE-01");
            StringBuilder sb = new StringBuilder();
            sb.append("{\n");
            sb.append("  \"invoiceHeader\": {\n");
            sb.append("    \"invoiceNumber\": \"").append(esc(localId)).append("\",\n");
            sb.append("    \"invoiceDateTime\": \"").append(esc(isoTimestamp == null ? Instant.now().toString() : isoTimestamp)).append("\",\n");
            sb.append("    \"sellerTIN\": \"").append(esc(sellerTin)).append("\",\n");
            sb.append("    \"buyerTIN\": ").append(buyerTin.isEmpty() ? "null" : "\"" + esc(buyerTin) + "\"").append(",\n");
            sb.append("    \"buyerName\": \"").append(esc(buyerName)).append("\",\n");
            sb.append("    \"siteId\": \"").append(esc(siteId)).append("\",\n");
            sb.append("    \"globalConfigVersion\": 1,\n");
            sb.append("    \"taxpayerConfigVersion\": 1,\n");
            sb.append("    \"terminalConfigVersion\": 1,\n");
            sb.append("    \"isReliefSupply\": false,\n");
            sb.append("    \"paymentMethod\": \"").append(esc(paymentMethod)).append("\"\n");
            sb.append("  },\n");
            sb.append("  \"invoiceLineItems\": [\n");
            for (int i = 0; i < items.size(); i++) {
                LineItem it = items.get(i);
                sb.append("    { \"id\": ").append(i + 1)
                  .append(", \"productCode\": \"").append(esc(it.productCode.isEmpty() ? "GEN-0" + (i + 1) : it.productCode))
                  .append("\", \"description\": \"").append(esc(it.name))
                  .append("\", \"unitPrice\": ").append(String.format("%.2f", it.unitPrice))
                  .append(", \"quantity\": ").append(it.qty)
                  .append(", \"total\": ").append(String.format("%.2f", it.lineSub()))
                  .append(", \"totalVAT\": ").append(String.format("%.2f", it.lineVat()))
                  .append(", \"taxRateId\": \"").append(it.tax.mraRateId).append("\", \"isProduct\": true }")
                  .append(i < items.size() - 1 ? "," : "").append("\n");
            }
            sb.append("  ],\n");
            sb.append("  \"invoiceSummary\": {\n");
            sb.append("    \"totalVAT\": ").append(String.format("%.2f", vatAmount)).append(",\n");
            sb.append("    \"totalInvoice\": ").append(String.format("%.2f", grandTotal));
            if (!offlineSig.isEmpty()) sb.append(",\n    \"offlineSignature\": \"").append(esc(offlineSig)).append("\"");
            sb.append("\n  }\n}");
            return sb.toString();
        }
    }

    // --- MRA EIS API & CRYPTO CLIENT ---
    static class EISTaxClient {
        boolean offlineSimulated = false;
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();

        String hmacSha512Base64(String data, String key) {
            try {
                Mac mac = Mac.getInstance("HmacSHA512");
                mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
                return Base64.getEncoder().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
            } catch (Exception e) { return ""; }
        }

        void submitOrQueue(Invoice inv) {
            if (inv.docType == DocType.QUOTE) {
                inv.status = SyncStatus.QUOTE;
                inv.fiscalRef = "QUOTE-ONLY";
                inv.qrPayload = "QUOTE:" + inv.localId;
                return;
            }
            if (offlineSimulated) {
                signOffline(inv);
                return;
            }
            try {
                submitToMra(inv);
            } catch (Exception e) {
                signOffline(inv);
            }
        }

        void signOffline(Invoice inv) {
            inv.status = SyncStatus.QUEUED_OFFLINE;
            inv.fiscalRef = "PENDING-SYNC";
            String secret = config.getProperty("secretKey", "offline-dev-secret");
            inv.offlineSig = hmacSha512Base64(inv.localId + "|" + inv.grandTotal + "|" + inv.isoTimestamp, secret);
            inv.qrPayload = "https://eis-portal.mra.mw/verify?offline=1&ref=" + inv.localId + "&sig=" +
                    inv.offlineSig.substring(0, Math.min(14, inv.offlineSig.length()));
        }

        void submitToMra(Invoice inv) throws IOException, InterruptedException {
            String mode = config.getProperty("apiMode", "SIMULATOR");
            if ("SIMULATOR".equals(mode)) {
                String code = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
                inv.status = SyncStatus.VALIDATED;
                inv.fiscalRef = "MW-EIS-" + LocalDate.now().format(DateTimeFormatter.ofPattern("yyMMdd")) + "-" + code;
                inv.qrPayload = "https://eis-portal.mra.mw/verify?ref=" + inv.fiscalRef +
                        "&tin=" + config.getProperty("sellerTin", "30001234") + "&amt=" + String.format("%.2f", inv.grandTotal);
                return;
            }
            String base = "PROD".equals(mode) ? "https://eis-api.mra.mw" : "https://dev-eis-api.mra.mw";
            String token = config.getProperty("bearerToken", "");
            String secret = config.getProperty("secretKey", "");
            if (token.isEmpty()) throw new IOException("Terminal not activated yet.");

            String body = inv.toMraJsonPayload();
            HttpRequest.Builder rb = HttpRequest.newBuilder()
                    .uri(URI.create(base + "/api/v1/sales/submit-sales-transaction"))
                    .timeout(Duration.ofSeconds(12))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + token);
            if (!secret.isEmpty()) rb.header("x-signature", hmacSha512Base64(body, secret));

            HttpResponse<String> resp = http.send(rb.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IOException("MRA HTTP " + resp.statusCode() + ": " + resp.body());
            }
            inv.status = SyncStatus.VALIDATED;
            inv.fiscalRef = extractJsonString(resp.body(), "invoiceReference", "EIS-" + resp.statusCode());
            inv.qrPayload = extractJsonString(resp.body(), "validationURL", "https://eis-portal.mra.mw/verify?ref=" + inv.fiscalRef);
        }

        String activateTerminal(String tac) throws IOException, InterruptedException {
            String mode = config.getProperty("apiMode", "SIMULATOR");
            if ("SIMULATOR".equals(mode)) {
                String tid = "SIM-TERM-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
                config.setProperty("terminalId", tid);
                config.setProperty("secretKey", UUID.randomUUID().toString().replace("-", ""));
                config.setProperty("bearerToken", "SIM-BEARER-TOKEN");
                config.setProperty("terminalActivated", "true");
                saveConfig();
                return "Activated in Simulator Mode (" + tid + ")";
            }
            String base = "PROD".equals(mode) ? "https://eis-api.mra.mw" : "https://dev-eis-api.mra.mw";
            String payload = "{\"terminalActivationCode\":\"" + esc(tac) + "\",\"environment\":{" +
                    "\"platform\":{\"osName\":\"" + esc(System.getProperty("os.name")) + "\",\"osVersion\":\"" + esc(System.getProperty("os.version")) +
                    "\",\"osBuild\":\"" + esc(System.getProperty("os.arch")) + "\",\"macAddress\":\"00-11-22-33-44-55\"}," +
                    "\"pos\":{\"productID\":\"" + esc(config.getProperty("productID", "MRA-desktop/taxbridge")) + "\",\"productVersion\":\"1.0.0\"}}}";

            HttpRequest req = HttpRequest.newBuilder().uri(URI.create(base + "/api/v1/onboarding/activate-terminal"))
                    .header("Content-Type", "application/json").header("accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IOException("MRA Activation HTTP " + resp.statusCode() + ": " + resp.body());
            }
            String tid = extractJsonString(resp.body(), "terminalId", "");
            String sec = extractJsonString(resp.body(), "secretKey", "");
            String tok = extractJsonString(resp.body(), "accessToken", extractJsonString(resp.body(), "token", ""));
            if (!tid.isEmpty() && !sec.isEmpty()) {
                HttpRequest conf = HttpRequest.newBuilder().uri(URI.create(base + "/api/v1/onboarding/terminal-activated-confirmation"))
                        .header("Content-Type", "application/json").header("x-signature", hmacSha512Base64(tac, sec))
                        .POST(HttpRequest.BodyPublishers.ofString("{\"terminalId\":\"" + esc(tid) + "\"}")).build();
                http.send(conf, HttpResponse.BodyHandlers.ofString());
            }
            config.setProperty("terminalId", tid);
            config.setProperty("secretKey", sec);
            config.setProperty("bearerToken", tok);
            config.setProperty("terminalActivated", "true");
            saveConfig();
            return "Activated & Confirmed Terminal: " + tid;
        }
    }

    // --- APP STATE ---
    private static final List<Invoice> ledger = new ArrayList<>();
    private static final List<Product> products = new ArrayList<>();
    private static final List<Purchase> purchases = new ArrayList<>();
    private static final EISTaxClient taxClient = new EISTaxClient();

    private static String activePage = "INVOICE";
    private static boolean showPreviewPane = true;
    private static boolean previewJsonMode = false;
    private static DocType draftDocType = DocType.INVOICE;
    private static final List<ItemRowControl> draftItemRows = new ArrayList<>();
    private static Invoice activePreviewInvoice;

    // --- UI REFS ---
    private static JFrame frame;
    private static CardLayout pageCards;
    private static JPanel pageHolder, itemsContainer;
    private static FloatingField fBarcode, fBuyerName, fBuyerTin, fIssueDate, fInvNumber, fDiscount;
    private static JComboBox<String> fPayMethod, fPayTerms;
    private static JCheckBox discountCheck;
    private static InvoicePaperCanvas paperCanvas;
    private static JTextArea jsonPreviewArea, vatReportArea;
    private static DefaultTableModel ledgerModel, productModel, purchaseModel;
    private static TableRowSorter<DefaultTableModel> ledgerSorter;
    private static JTable ledgerTable, productTable;
    private static JLabel dashSalesLbl, dashProfitLbl, dashVatLbl, dashDebtLbl, dashAlertLbl, dashShiftLbl;
    private static JLabel purSummaryLbl;
    private static SidebarButton navDash, navInv, navTx, navStock, navPur, navRep, navSet;
    private static String txFilterMode = "ALL", txSearch = "";

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); } catch (Exception ignored) {}
            loadConfig();
            loadProducts();
            loadPurchases();
            loadLedger();
            if (draftItemRows.isEmpty()) {
                Product p0 = products.isEmpty() ? null : products.get(0);
                draftItemRows.add(p0 != null
                        ? new ItemRowControl(p0.code, p0.name, "1", p0.costPrice, String.valueOf((long) p0.sellPrice), p0.tax)
                        : new ItemRowControl("CEM-050", "Portland Cement 50kg", "1", 18500, "22500", TaxCategory.STANDARD_17_5));
            }
            applyPalette();
            frame = new JFrame("TaxBridge Business OS — Malawi MRA EIS & POS Suite");
            frame.setSize(1380, 840);
            frame.setMinimumSize(new Dimension(1120, 720));
            frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            frame.setLocationRelativeTo(null);
            rebuildFullWindow();
            frame.setVisible(true);
            if (fBarcode != null && "INVOICE".equals(activePage)) {
                SwingUtilities.invokeLater(() -> fBarcode.requestFocusInWindow());
            }
        });
    }

    private static void rebuildFullWindow() {
        applyPalette();
        frame.setJMenuBar(createTopMenuBar());

        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(BG_MAIN);
        root.add(createSidebar(), BorderLayout.WEST);

        pageCards = new CardLayout();
        pageHolder = new JPanel(pageCards);
        pageHolder.setOpaque(false);

        pageHolder.add(createDashboardPage(), "DASHBOARD");
        pageHolder.add(createInvoiceWorkspace(), "INVOICE");
        pageHolder.add(createTransactionsPage(), "TRANSACTIONS");
        pageHolder.add(createInventoryPage(), "INVENTORY");
        pageHolder.add(createPurchasesPage(), "PURCHASES");
        pageHolder.add(createReportsPage(), "REPORTS");
        pageHolder.add(createSettingsPage(), "SETTINGS");

        root.add(pageHolder, BorderLayout.CENTER);
        frame.setContentPane(root);
        switchPage(activePage);
        refreshAllData();
        syncDraftToPreview();
        frame.revalidate();
        frame.repaint();
    }

    // --- TOP MENU BAR ---
    private static JMenuBar createTopMenuBar() {
        JMenuBar bar = new JMenuBar();
        bar.setBackground(BG_CARD);
        bar.setBorder(new MatteBorder(0, 0, 1, 0, BORDER_LINE));
        int mask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();

        JMenu file = new JMenu("File");
        JMenuItem mPrtA4 = new JMenuItem("Print Invoice / Receipt (A4)...");
        mPrtA4.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_P, mask));
        mPrtA4.addActionListener(e -> printInvoice(activePreviewInvoice, 430));

        JMenuItem mPrt80 = new JMenuItem("Print 80mm Thermal Till Slip...");
        mPrt80.addActionListener(e -> printInvoice(activePreviewInvoice, 200));

        JMenuItem mExp = new JMenuItem("Export Sales Ledger CSV...");
        mExp.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_E, mask));
        mExp.addActionListener(e -> exportLedgerCsv());

        JMenuItem mExt = new JMenuItem("Exit");
        mExt.addActionListener(e -> System.exit(0));
        file.add(mPrtA4); file.add(mPrt80); file.add(mExp); file.addSeparator(); file.add(mExt);

        JMenu ops = new JMenu("Operations");
        JMenuItem mNew = new JMenuItem("Create Invoice / Focus Barcode Scanner");
        mNew.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_B, mask));
        mNew.addActionListener(e -> {
            switchPage("INVOICE");
            if (fBarcode != null) SwingUtilities.invokeLater(() -> fBarcode.requestFocusInWindow());
        });
        JMenuItem mInv = new JMenuItem("Inventory & Stock");
        mInv.addActionListener(e -> switchPage("INVENTORY"));
        JMenuItem mPur = new JMenuItem("Log Purchase / Input VAT");
        mPur.addActionListener(e -> switchPage("PURCHASES"));
        ops.add(mNew); ops.add(mInv); ops.add(mPur);

        JMenu excel = new JMenu("Excel");
        JMenuItem mImp = new JMenuItem("Import Sales CSV...");
        mImp.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_I, mask));
        mImp.addActionListener(e -> importSalesCsv());
        JMenuItem mSam = new JMenuItem("Create Sample Sales CSV");
        mSam.addActionListener(e -> createSampleCsv());
        excel.add(mImp); excel.add(mSam);

        JMenu comp = new JMenu("MRA Compliance");
        JMenuItem mSync = new JMenuItem("Sync Offline Queue");
        mSync.addActionListener(e -> syncOfflineQueue());
        JMenuItem mNet = new JMenuItem("Toggle Online / Offline Simulation");
        mNet.addActionListener(e -> { taxClient.offlineSimulated = !taxClient.offlineSimulated; rebuildFullWindow(); });
        JMenuItem mVat = new JMenuItem("View VAT Return & Z-Report");
        mVat.addActionListener(e -> switchPage("REPORTS"));
        comp.add(mSync); comp.add(mNet); comp.add(mVat);

        bar.add(file); bar.add(ops); bar.add(excel); bar.add(comp);
        return bar;
    }

    // --- LEFT SIDEBAR ---
    private static JPanel createSidebar() {
        JPanel side = new JPanel(new BorderLayout());
        side.setPreferredSize(new Dimension(225, 0));
        side.setBackground(BG_SIDEBAR);
        side.setBorder(new CompoundBorder(new MatteBorder(0, 0, 0, 1, BORDER_LINE), new EmptyBorder(14, 14, 14, 14)));

        JPanel top = new JPanel();
        top.setOpaque(false);
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));

        JPanel brand = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        brand.setOpaque(false); brand.setAlignmentX(Component.LEFT_ALIGNMENT);
        brand.add(new JLabel(new FlatIcon(FlatIcon.Kind.LOGO, BLUE_PRIMARY, 22)));
        JLabel bName = new JLabel("taxbridge OS");
        bName.setFont(new Font("SansSerif", Font.BOLD, 16));
        bName.setForeground(TEXT_MAIN);
        brand.add(bName);

        ModernSearchBox search = new ModernSearchBox("Search invoices...", "Ctrl F");
        search.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        search.setAlignmentX(Component.LEFT_ALIGNMENT);
        search.field.getDocument().addDocumentListener(new DocumentListener() {
            void upd() {
                txSearch = search.field.getText().trim();
                if (!txSearch.isEmpty() && !"TRANSACTIONS".equals(activePage)) switchPage("TRANSACTIONS");
                applyLedgerFilter();
            }
            @Override public void insertUpdate(DocumentEvent e) { upd(); }
            @Override public void removeUpdate(DocumentEvent e) { upd(); }
            @Override public void changedUpdate(DocumentEvent e) { upd(); }
        });

        JLabel mLbl = new JLabel("BUSINESS OS");
        mLbl.setFont(new Font("SansSerif", Font.BOLD, 10));
        mLbl.setForeground(TEXT_FAINT);
        mLbl.setBorder(new EmptyBorder(12, 6, 6, 0));
        mLbl.setAlignmentX(Component.LEFT_ALIGNMENT);

        navDash  = new SidebarButton("Dashboard", FlatIcon.Kind.HOME, () -> switchPage("DASHBOARD"));
        navInv   = new SidebarButton("POS & Invoicing", FlatIcon.Kind.INVOICE, () -> switchPage("INVOICE"));
        navTx    = new SidebarButton("Sales & Debtors", FlatIcon.Kind.TX, () -> switchPage("TRANSACTIONS"));
        navStock = new SidebarButton("Inventory & Stock", FlatIcon.Kind.LAYERS, () -> switchPage("INVENTORY"));
        navPur   = new SidebarButton("Purchases & Input VAT", FlatIcon.Kind.EXCEL, () -> switchPage("PURCHASES"));
        navRep   = new SidebarButton("VAT & Z-Report", FlatIcon.Kind.REPORT, () -> switchPage("REPORTS"));

        top.add(brand); top.add(Box.createVerticalStrut(12)); top.add(search); top.add(mLbl);
        for (SidebarButton b : List.of(navDash, navInv, navTx, navStock, navPur, navRep)) {
            top.add(b); top.add(Box.createVerticalStrut(2));
        }

        JPanel bottom = new JPanel();
        bottom.setOpaque(false);
        bottom.setLayout(new BoxLayout(bottom, BoxLayout.Y_AXIS));

        int qCount = countQueued();
        JPanel netCard = new JPanel(new BorderLayout(6, 0));
        netCard.setOpaque(true);
        netCard.setBackground(taxClient.offlineSimulated ? PILL_AMBER_BG : PILL_GREEN_BG);
        netCard.setBorder(new EmptyBorder(7, 10, 7, 10));
        netCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        netCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        netCard.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        JLabel nLbl = new JLabel(taxClient.offlineSimulated ? "● Offline Queue" : "● MRA EIS (" + config.getProperty("apiMode", "SIM") + ")");
        nLbl.setFont(new Font("SansSerif", Font.BOLD, 11));
        nLbl.setForeground(taxClient.offlineSimulated ? PILL_AMBER_FG : PILL_GREEN_FG);
        JLabel qLbl = new JLabel(qCount > 0 ? qCount + " pending" : "OK");
        qLbl.setFont(new Font("SansSerif", Font.BOLD, 10));
        qLbl.setForeground(taxClient.offlineSimulated ? PILL_AMBER_FG : PILL_GREEN_FG);
        netCard.add(nLbl, BorderLayout.WEST); netCard.add(qLbl, BorderLayout.EAST);
        netCard.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { taxClient.offlineSimulated = !taxClient.offlineSimulated; rebuildFullWindow(); }
        });

        navSet = new SidebarButton("EIS Setup & Excel", FlatIcon.Kind.SETTINGS, () -> switchPage("SETTINGS"));

        JPanel darkRow = new JPanel(new BorderLayout());
        darkRow.setOpaque(false); darkRow.setBorder(new EmptyBorder(5, 8, 5, 4));
        darkRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        darkRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel dLbl = new JLabel("Dark Mode", new FlatIcon(FlatIcon.Kind.MOON, TEXT_MUTED, 14), SwingConstants.LEFT);
        dLbl.setIconTextGap(9); dLbl.setFont(new Font("SansSerif", Font.PLAIN, 12)); dLbl.setForeground(TEXT_MUTED);
        ToggleSwitch dSw = new ToggleSwitch(darkMode);
        dSw.addActionListener(e -> { darkMode = dSw.isSelected(); rebuildFullWindow(); });
        darkRow.add(dLbl, BorderLayout.WEST); darkRow.add(dSw, BorderLayout.EAST);

        RoundedBox prof = new RoundedBox(10, BG_CARD, BORDER_LINE);
        prof.setLayout(new BorderLayout(8, 0)); prof.setBorder(new EmptyBorder(8, 10, 8, 10));
        prof.setMaximumSize(new Dimension(Integer.MAX_VALUE, 48)); prof.setAlignmentX(Component.LEFT_ALIGNMENT);
        prof.add(new JLabel(new FlatIcon(FlatIcon.Kind.AVATAR, BLUE_PRIMARY, 26)), BorderLayout.WEST);
        JPanel pt = new JPanel(new GridLayout(2, 1)); pt.setOpaque(false);
        JLabel pn = new JLabel(truncate(config.getProperty("sellerName", "Malawi Traders Ltd"), 17));
        pn.setFont(new Font("SansSerif", Font.BOLD, 11)); pn.setForeground(TEXT_MAIN);
        JLabel pti = new JLabel("TIN: " + config.getProperty("sellerTin", "30001234"));
        pti.setFont(new Font("SansSerif", Font.PLAIN, 10)); pti.setForeground(TEXT_MUTED);
        pt.add(pn); pt.add(pti); prof.add(pt, BorderLayout.CENTER);

        bottom.add(netCard); bottom.add(Box.createVerticalStrut(6));
        bottom.add(navSet); bottom.add(darkRow); bottom.add(Box.createVerticalStrut(6)); bottom.add(prof);

        side.add(top, BorderLayout.NORTH);
        side.add(bottom, BorderLayout.SOUTH);
        return side;
    }

    // --- 1. DASHBOARD PAGE ---
    private static JPanel createDashboardPage() {
        JPanel p = new JPanel(new BorderLayout(0, 16));
        p.setBackground(BG_MAIN);
        p.setBorder(new EmptyBorder(22, 26, 22, 26));

        JPanel hdr = new JPanel(new BorderLayout()); hdr.setOpaque(false);
        JLabel h1 = new JLabel("Business OS Command Center");
        h1.setFont(new Font("SansSerif", Font.BOLD, 20)); h1.setForeground(TEXT_MAIN);
        JPanel hBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0)); hBtns.setOpaque(false);
        PillButton bNew = new PillButton("+ POS / New Invoice", BLUE_PRIMARY, Color.WHITE, BLUE_HOVER, null);
        bNew.addActionListener(e -> {
            switchPage("INVOICE");
            if (fBarcode != null) SwingUtilities.invokeLater(() -> fBarcode.requestFocusInWindow());
        });
        PillButton bSync = new PillButton("Sync Offline Queue", BG_CARD, TEXT_MAIN, BG_SEGMENT, BORDER_LINE);
        bSync.addActionListener(e -> syncOfflineQueue());
        hBtns.add(bSync); hBtns.add(bNew);
        hdr.add(h1, BorderLayout.WEST); hdr.add(hBtns, BorderLayout.EAST);

        JPanel kpis = new JPanel(new GridLayout(1, 4, 14, 0));
        kpis.setOpaque(false); kpis.setPreferredSize(new Dimension(0, 105));
        dashSalesLbl  = new JLabel(); dashProfitLbl = new JLabel();
        dashVatLbl    = new JLabel(); dashDebtLbl   = new JLabel();
        kpis.add(makeKpiBox("GROSS REVENUE (INCL. VAT)", dashSalesLbl, TEXT_MAIN, "Fiscalized sales"));
        kpis.add(makeKpiBox("EST. NET PROFIT", dashProfitLbl, PILL_GREEN_FG, "Sales - COGS - Expenses"));
        kpis.add(makeKpiBox("NET VAT PAYABLE (MRA)", dashVatLbl, BLUE_PRIMARY, "Output VAT - Input VAT"));
        kpis.add(makeKpiBox("UNPAID DEBTORS", dashDebtLbl, PILL_RED_FG, "Credit receivables"));

        JPanel top = new JPanel(new BorderLayout(0, 14)); top.setOpaque(false);
        top.add(hdr, BorderLayout.NORTH); top.add(kpis, BorderLayout.CENTER);

        JPanel midGrid = new JPanel(new GridLayout(1, 2, 14, 0));
        midGrid.setOpaque(false);

        RoundedBox shiftCard = new RoundedBox(12, BG_CARD, BORDER_LINE);
        shiftCard.setLayout(new BorderLayout(0, 10)); shiftCard.setBorder(new EmptyBorder(16, 18, 16, 18));
        JLabel sTitle = new JLabel("Shift Payment Channel Breakdown");
        sTitle.setFont(new Font("SansSerif", Font.BOLD, 14)); sTitle.setForeground(TEXT_MAIN);
        dashShiftLbl = new JLabel(); dashShiftLbl.setFont(new Font("SansSerif", Font.PLAIN, 13)); dashShiftLbl.setForeground(TEXT_MUTED);
        dashShiftLbl.setVerticalAlignment(SwingConstants.TOP);
        PillButton zBtn = new PillButton("Open Full VAT & Z-Report", BG_SEGMENT, TEXT_MAIN, BORDER_LINE, BORDER_LINE);
        zBtn.addActionListener(e -> switchPage("REPORTS"));
        shiftCard.add(sTitle, BorderLayout.NORTH); shiftCard.add(dashShiftLbl, BorderLayout.CENTER); shiftCard.add(zBtn, BorderLayout.SOUTH);

        RoundedBox alertCard = new RoundedBox(12, BG_CARD, BORDER_LINE);
        alertCard.setLayout(new BorderLayout(0, 10)); alertCard.setBorder(new EmptyBorder(16, 18, 16, 18));
        JLabel aTitle = new JLabel("Compliance & Stock Health Alerts");
        aTitle.setFont(new Font("SansSerif", Font.BOLD, 14)); aTitle.setForeground(TEXT_MAIN);
        dashAlertLbl = new JLabel(); dashAlertLbl.setFont(new Font("SansSerif", Font.PLAIN, 13)); dashAlertLbl.setForeground(TEXT_MUTED);
        dashAlertLbl.setVerticalAlignment(SwingConstants.TOP);
        PillButton invBtn = new PillButton("Manage Stock & Reorders", BG_SEGMENT, TEXT_MAIN, BORDER_LINE, BORDER_LINE);
        invBtn.addActionListener(e -> switchPage("INVENTORY"));
        alertCard.add(aTitle, BorderLayout.NORTH); alertCard.add(dashAlertLbl, BorderLayout.CENTER); alertCard.add(invBtn, BorderLayout.SOUTH);

        midGrid.add(shiftCard); midGrid.add(alertCard);
        p.add(top, BorderLayout.NORTH);
        p.add(midGrid, BorderLayout.CENTER);
        return p;
    }

    private static JPanel makeKpiBox(String lbl, JLabel val, Color acc, String sub) {
        RoundedBox box = new RoundedBox(12, BG_CARD, BORDER_LINE);
        box.setLayout(new BorderLayout(0, 4)); box.setBorder(new EmptyBorder(12, 16, 12, 16));
        JLabel t = new JLabel(lbl); t.setFont(new Font("SansSerif", Font.BOLD, 10)); t.setForeground(TEXT_MUTED);
        val.setFont(new Font("SansSerif", Font.BOLD, 19)); val.setForeground(acc);
        JLabel s = new JLabel(sub); s.setFont(new Font("SansSerif", Font.PLAIN, 11)); s.setForeground(TEXT_FAINT);
        box.add(t, BorderLayout.NORTH); box.add(val, BorderLayout.CENTER); box.add(s, BorderLayout.SOUTH);
        return box;
    }

    // --- 2. CREATE INVOICE / QUOTE + BARCODE SCANNER WORKSPACE ---
    private static JPanel createInvoiceWorkspace() {
        JPanel split = new JPanel(new GridLayout(1, showPreviewPane ? 2 : 1));
        split.setOpaque(false);

        JPanel formOuter = new JPanel(new BorderLayout());
        formOuter.setBackground(BG_MAIN);
        formOuter.setBorder(new EmptyBorder(16, 22, 16, 22));

        JPanel hdr = new JPanel(); hdr.setOpaque(false); hdr.setLayout(new BoxLayout(hdr, BoxLayout.Y_AXIS));
        JLabel bc = new JLabel("POS & Invoicing  >  Create Invoice or Quotation");
        bc.setFont(new Font("SansSerif", Font.PLAIN, 11)); bc.setForeground(TEXT_MUTED); bc.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel tRow = new JPanel(new BorderLayout()); tRow.setOpaque(false);
        tRow.setAlignmentX(Component.LEFT_ALIGNMENT); tRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
        JPanel tl = new JPanel(new GridLayout(2, 1)); tl.setOpaque(false);
        JLabel h1 = new JLabel("POS & Create Invoice"); h1.setFont(new Font("SansSerif", Font.BOLD, 18)); h1.setForeground(TEXT_MAIN);
        JLabel sb = new JLabel("Scan barcodes (Enter), deduct stock, and validate with MRA EIS.");
        sb.setFont(new Font("SansSerif", Font.PLAIN, 12)); sb.setForeground(TEXT_MUTED);
        tl.add(h1); tl.add(sb);

        JPanel pTog = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 6)); pTog.setOpaque(false);
        JLabel pLbl = new JLabel("Show Preview"); pLbl.setFont(new Font("SansSerif", Font.BOLD, 12)); pLbl.setForeground(TEXT_MAIN);
        ToggleSwitch pSw = new ToggleSwitch(showPreviewPane);
        pSw.addActionListener(e -> { showPreviewPane = pSw.isSelected(); rebuildFullWindow(); });
        pTog.add(pLbl); pTog.add(pSw);
        tRow.add(tl, BorderLayout.WEST); tRow.add(pTog, BorderLayout.EAST);

        int segIdx = taxClient.offlineSimulated ? 2 : (draftDocType == DocType.QUOTE ? 1 : 0);
        SegmentedPillBar seg = new SegmentedPillBar(new String[]{"Tax Invoice", "Quotation (Draft)", "Offline Mode"}, segIdx, i -> {
            if (i == 0) { draftDocType = DocType.INVOICE; taxClient.offlineSimulated = false; rebuildFullWindow(); }
            else if (i == 1) { draftDocType = DocType.QUOTE; rebuildFullWindow(); }
            else { draftDocType = DocType.INVOICE; taxClient.offlineSimulated = true; rebuildFullWindow(); }
        });
        seg.setAlignmentX(Component.LEFT_ALIGNMENT); seg.setMaximumSize(new Dimension(Integer.MAX_VALUE, 35));

        hdr.add(bc); hdr.add(Box.createVerticalStrut(8)); hdr.add(tRow);
        hdr.add(Box.createVerticalStrut(10)); hdr.add(seg); hdr.add(Box.createVerticalStrut(12));

        JPanel body = new JPanel(); body.setOpaque(false); body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));

        // BARCODE SCANNER INPUT (USB / Bluetooth Keyboard Wedge)
        fBarcode = new FloatingField("Scan Barcode (Ctrl+B) — Press Enter", "Scan SKU or type CEM-050, IRN-28G, MED-100...", FlatIcon.Kind.BARCODE);
        fBarcode.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));
        fBarcode.setAlignmentX(Component.LEFT_ALIGNMENT);
        fBarcode.addActionListener(e -> {
            String code = fBarcode.getText().trim();
            if (!code.isEmpty()) {
                handleBarcodeScan(code);
                fBarcode.setText("");
                SwingUtilities.invokeLater(() -> fBarcode.requestFocusInWindow());
            }
        });
        body.add(fBarcode);
        body.add(Box.createVerticalStrut(10));

        if (fBuyerName == null) {
            fBuyerName = new FloatingField("Buyer / Company*", "Walk-in Customer or Company", FlatIcon.Kind.USER);
            fBuyerName.setText("Walk-in Customer");
        }
        if (fBuyerTin == null)  fBuyerTin  = new FloatingField("Buyer TIN (B2B)", "Optional for B2C", FlatIcon.Kind.BUILDING);
        if (fIssueDate == null) fIssueDate = new FloatingField("Date Issue*", LocalDate.now().toString(), FlatIcon.Kind.CALENDAR);
        if (fInvNumber == null) {
            fInvNumber = new FloatingField("Document Number", "", FlatIcon.Kind.HASH);
            fInvNumber.setText((draftDocType == DocType.QUOTE ? "QT-" : "INV-") + (ledger.size() + 1001));
        }
        if (fPayMethod == null) {
            fPayMethod = new JComboBox<>(new String[]{"Cash", "Airtel Money", "TNM Mpamba", "Bank Transfer", "Card"});
            fPayMethod.setBackground(Color.WHITE); fPayMethod.addActionListener(e -> syncDraftToPreview());
        }
        if (fPayTerms == null) {
            fPayTerms = new JComboBox<>(new String[]{"Paid Immediately", "Unpaid (Credit / Debtor)"});
            fPayTerms.setBackground(Color.WHITE); fPayTerms.addActionListener(e -> syncDraftToPreview());
        }

        JPanel r1 = new JPanel(new GridLayout(1, 2, 10, 0)); r1.setOpaque(false);
        r1.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46)); r1.setAlignmentX(Component.LEFT_ALIGNMENT);
        r1.add(fBuyerName); r1.add(fBuyerTin);

        JPanel r2 = new JPanel(new GridLayout(1, 2, 10, 0)); r2.setOpaque(false);
        r2.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46)); r2.setAlignmentX(Component.LEFT_ALIGNMENT);
        r2.add(fIssueDate); r2.add(fInvNumber);

        JPanel r3 = new JPanel(new GridLayout(1, 2, 10, 0)); r3.setOpaque(false);
        r3.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36)); r3.setAlignmentX(Component.LEFT_ALIGNMENT);
        r3.add(fPayMethod); r3.add(fPayTerms);

        body.add(r1); body.add(Box.createVerticalStrut(8));
        body.add(r2); body.add(Box.createVerticalStrut(8));
        body.add(r3); body.add(Box.createVerticalStrut(14));

        JLabel itHdr = new JLabel("Invoice Items / Inventory Picker");
        itHdr.setFont(new Font("SansSerif", Font.BOLD, 13)); itHdr.setForeground(TEXT_MAIN); itHdr.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(itHdr); body.add(Box.createVerticalStrut(8));

        itemsContainer = new JPanel(); itemsContainer.setOpaque(false);
        itemsContainer.setLayout(new BoxLayout(itemsContainer, BoxLayout.Y_AXIS)); itemsContainer.setAlignmentX(Component.LEFT_ALIGNMENT);
        rebuildItemCards();
        body.add(itemsContainer);

        PillButton addIt = new PillButton("+ Add Item Line", BG_CARD, TEXT_MAIN, BG_SEGMENT, BORDER_LINE);
        addIt.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34)); addIt.setAlignmentX(Component.LEFT_ALIGNMENT);
        addIt.addActionListener(e -> {
            draftItemRows.add(new ItemRowControl("CUSTOM", "", "1", 0, "0", TaxCategory.STANDARD_17_5));
            rebuildItemCards(); syncDraftToPreview();
        });
        body.add(addIt); body.add(Box.createVerticalStrut(10));

        JPanel discRow = new JPanel(new BorderLayout(10, 0)); discRow.setOpaque(false);
        discRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44)); discRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        if (discountCheck == null) {
            discountCheck = new JCheckBox("Add Discount (MWK)"); discountCheck.setOpaque(false);
            discountCheck.setFont(new Font("SansSerif", Font.BOLD, 12));
            discountCheck.addActionListener(e -> syncDraftToPreview());
        }
        discountCheck.setForeground(TEXT_MAIN);
        if (fDiscount == null) fDiscount = new FloatingField("Discount MWK", "0.00", FlatIcon.Kind.COIN);
        fDiscount.setPreferredSize(new Dimension(150, 42));
        discRow.add(discountCheck, BorderLayout.WEST); discRow.add(fDiscount, BorderLayout.EAST);
        body.add(discRow);

        attachLiveSync(fBuyerName, fBuyerTin, fIssueDate, fInvNumber, fDiscount);

        JScrollPane sc = new JScrollPane(body); sc.setBorder(null); sc.setOpaque(false); sc.getViewport().setOpaque(false);
        sc.getVerticalScrollBar().setUnitIncrement(14);
        formOuter.add(hdr, BorderLayout.NORTH); formOuter.add(sc, BorderLayout.CENTER);
        split.add(formOuter);

        if (showPreviewPane) split.add(createRightPreviewPane());
        return split;
    }

    private static void handleBarcodeScan(String code) {
        Product match = null;
        for (Product pr : products) {
            if (pr.code.equalsIgnoreCase(code)) {
                match = pr;
                break;
            }
        }
        if (match == null) {
            Toolkit.getDefaultToolkit().beep();
            JOptionPane.showMessageDialog(frame,
                    "Barcode not found in Inventory: " + code + "\nAdd it under 'Inventory & Stock' first.",
                    "Unknown Barcode", JOptionPane.WARNING_MESSAGE);
            return;
        }
        for (ItemRowControl row : draftItemRows) {
            if (match.code.equalsIgnoreCase(row.productCode)) {
                int cur = parseIntSafe(row.qtyField.getText().trim(), 1);
                row.guard = true;
                row.qtyField.setText(String.valueOf(cur + 1));
                row.guard = false;
                rebuildItemCards();
                syncDraftToPreview();
                return;
            }
        }
        if (draftItemRows.size() == 1 && draftItemRows.get(0).nameField.getText().trim().isEmpty()) {
            draftItemRows.clear();
        }
        draftItemRows.add(new ItemRowControl(
                match.code, match.name, "1", match.costPrice,
                String.valueOf((long) match.sellPrice), match.tax
        ));
        rebuildItemCards();
        syncDraftToPreview();
    }

    private static JPanel createRightPreviewPane() {
        JPanel right = new JPanel(new BorderLayout());
        right.setBackground(BG_WELL);
        right.setBorder(new MatteBorder(0, 1, 0, 0, BORDER_LINE));

        JPanel topBar = new JPanel(new BorderLayout(8, 0));
        topBar.setBackground(BG_WELL); topBar.setBorder(new EmptyBorder(14, 18, 10, 18));

        JPanel lAct = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0)); lAct.setOpaque(false);
        JLabel pT = new JLabel("Preview"); pT.setFont(new Font("SansSerif", Font.BOLD, 15)); pT.setForeground(TEXT_MAIN);
        SegmentedPillBar sw = new SegmentedPillBar(new String[]{"Receipt", "MRA JSON"}, previewJsonMode ? 1 : 0, i -> {
            previewJsonMode = (i == 1); rebuildFullWindow();
        });
        sw.setPreferredSize(new Dimension(145, 31));
        lAct.add(pT); lAct.add(sw);

        JPanel rAct = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0)); rAct.setOpaque(false);
        PillButton prtBtn = new PillButton("Print", BG_CARD, TEXT_MAIN, BG_SEGMENT, BORDER_LINE);
        prtBtn.setIcon(new FlatIcon(FlatIcon.Kind.PRINT, TEXT_MUTED, 13));
        prtBtn.addActionListener(e -> printInvoice(activePreviewInvoice, 430));

        String ctaText = draftDocType == DocType.QUOTE ? "Save Quotation" : "Issue & Fiscalize";
        PillButton sendBtn = new PillButton(ctaText, BLUE_PRIMARY, Color.WHITE, BLUE_HOVER, null);
        sendBtn.setIcon(new FlatIcon(FlatIcon.Kind.SEND, Color.WHITE, 13));
        sendBtn.addActionListener(e -> issueCurrentDraft());
        rAct.add(prtBtn); rAct.add(sendBtn);

        topBar.add(lAct, BorderLayout.WEST); topBar.add(rAct, BorderLayout.EAST);
        right.add(topBar, BorderLayout.NORTH);

        if (!previewJsonMode) {
            paperCanvas = new InvoicePaperCanvas();
            JScrollPane sc = new JScrollPane(paperCanvas); sc.setBorder(null);
            sc.getViewport().setBackground(BG_WELL); sc.getVerticalScrollBar().setUnitIncrement(14);
            right.add(sc, BorderLayout.CENTER);
        } else {
            jsonPreviewArea = new JTextArea(); jsonPreviewArea.setEditable(false);
            jsonPreviewArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
            jsonPreviewArea.setBackground(BG_CARD); jsonPreviewArea.setForeground(TEXT_MAIN);
            jsonPreviewArea.setBorder(new EmptyBorder(14, 14, 14, 14));
            JPanel pad = new JPanel(new BorderLayout()); pad.setOpaque(false); pad.setBorder(new EmptyBorder(8, 18, 18, 18));
            JScrollPane js = new JScrollPane(jsonPreviewArea); js.setBorder(new LineBorder(BORDER_LINE, 1));
            pad.add(js, BorderLayout.CENTER); right.add(pad, BorderLayout.CENTER);
        }
        return right;
    }

    private static void rebuildItemCards() {
        if (itemsContainer == null) return;
        itemsContainer.removeAll();
        for (int idx = 0; idx < draftItemRows.size(); idx++) {
            ItemRowControl row = draftItemRows.get(idx);
            RoundedBox card = new RoundedBox(10, BG_CARD, BORDER_LINE);
            card.setLayout(new BorderLayout(0, 6)); card.setBorder(new EmptyBorder(10, 12, 10, 12));
            card.setMaximumSize(new Dimension(Integer.MAX_VALUE, 175)); card.setAlignmentX(Component.LEFT_ALIGNMENT);

            JPanel hdr = new JPanel(new BorderLayout(8, 0)); hdr.setOpaque(false);
            JLabel itTitle = new JLabel("Item " + (idx + 1));
            itTitle.setFont(new Font("SansSerif", Font.BOLD, 11)); itTitle.setForeground(TEXT_MUTED);
            hdr.add(itTitle, BorderLayout.WEST);

            if (draftItemRows.size() > 1) {
                JButton del = new JButton(new FlatIcon(FlatIcon.Kind.TRASH, TEXT_MUTED, 13));
                del.setBorderPainted(false); del.setContentAreaFilled(false); del.setFocusPainted(false);
                del.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                final int rIdx = idx;
                del.addActionListener(e -> { draftItemRows.remove(rIdx); rebuildItemCards(); syncDraftToPreview(); });
                hdr.add(del, BorderLayout.EAST);
            }

            row.productPicker.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
            row.nameField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
            JPanel sub = new JPanel(new GridLayout(1, 3, 8, 0)); sub.setOpaque(false);
            sub.add(row.qtyField); sub.add(row.taxBox); sub.add(row.priceField);

            JPanel inner = new JPanel(); inner.setOpaque(false); inner.setLayout(new BoxLayout(inner, BoxLayout.Y_AXIS));
            inner.add(row.productPicker); inner.add(Box.createVerticalStrut(6));
            inner.add(row.nameField); inner.add(Box.createVerticalStrut(6)); inner.add(sub);

            card.add(hdr, BorderLayout.NORTH); card.add(inner, BorderLayout.CENTER);
            itemsContainer.add(card); itemsContainer.add(Box.createVerticalStrut(8));
        }
        itemsContainer.revalidate(); itemsContainer.repaint();
    }

    // --- 3. TRANSACTIONS, DEBTORS & QUOTES PAGE ---
    private static JPanel createTransactionsPage() {
        JPanel p = new JPanel(new BorderLayout(0, 12));
        p.setBackground(BG_MAIN); p.setBorder(new EmptyBorder(22, 26, 22, 26));

        JPanel hdr = new JPanel(new BorderLayout(10, 0)); hdr.setOpaque(false);
        JLabel h1 = new JLabel("Sales, Quotations & Debtors");
        h1.setFont(new Font("SansSerif", Font.BOLD, 20)); h1.setForeground(TEXT_MAIN);

        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0)); btns.setOpaque(false);
        PillButton bPay = new PillButton("Record Payment", BLUE_PRIMARY, Color.WHITE, BLUE_HOVER, null);
        bPay.addActionListener(e -> recordPaymentOnSelected());
        PillButton bConv = new PillButton("Convert Quote -> Invoice", BG_CARD, TEXT_MAIN, BG_SEGMENT, BORDER_LINE);
        bConv.addActionListener(e -> convertSelectedQuote());
        PillButton bPrt = new PillButton("Print", BG_CARD, TEXT_MAIN, BG_SEGMENT, BORDER_LINE);
        bPrt.addActionListener(e -> {
            Invoice inv = getSelectedLedgerInvoice();
            if (inv != null) printInvoice(inv, 430);
        });
        PillButton bSync = new PillButton("Sync Queue", BG_CARD, TEXT_MAIN, BG_SEGMENT, BORDER_LINE);
        bSync.addActionListener(e -> syncOfflineQueue());
        btns.add(bPay); btns.add(bConv); btns.add(bPrt); btns.add(bSync);
        hdr.add(h1, BorderLayout.WEST); hdr.add(btns, BorderLayout.EAST);

        JPanel filterBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0)); filterBar.setOpaque(false);
        for (String[] f : new String[][]{{"All", "ALL"}, {"Paid", "PAID"}, {"Unpaid / Debtors", "DEBTORS"}, {"Quotations", "QUOTES"}, {"Offline Queue", "QUEUED"}}) {
            boolean act = txFilterMode.equals(f[1]);
            PillButton fb = new PillButton(f[0], act ? BLUE_PRIMARY : BG_SEGMENT, act ? Color.WHITE : TEXT_MAIN, BORDER_LINE, BORDER_LINE);
            fb.addActionListener(e -> { txFilterMode = f[1]; rebuildFullWindow(); });
            filterBar.add(fb);
        }

        JPanel top = new JPanel(new BorderLayout(0, 10)); top.setOpaque(false);
        top.add(hdr, BorderLayout.NORTH); top.add(filterBar, BorderLayout.SOUTH);

        String[] cols = {"Doc #", "Type", "Date", "Buyer", "Total (MWK)", "Paid", "Balance Due", "Payment", "MRA Status", "Fiscal Ref"};
        ledgerModel = new DefaultTableModel(cols, 0) { @Override public boolean isCellEditable(int r, int c) { return false; } };
        ledgerTable = new JTable(ledgerModel);
        ledgerSorter = new TableRowSorter<>(ledgerModel);
        ledgerTable.setRowSorter(ledgerSorter);
        ledgerTable.setRowHeight(38); ledgerTable.setShowVerticalLines(false);
        ledgerTable.setGridColor(BORDER_LINE); ledgerTable.setBackground(BG_CARD); ledgerTable.setForeground(TEXT_MAIN);
        ledgerTable.getTableHeader().setPreferredSize(new Dimension(0, 34));
        ledgerTable.getColumnModel().getColumn(7).setCellRenderer(new PillStatusRenderer());
        ledgerTable.getColumnModel().getColumn(8).setCellRenderer(new PillStatusRenderer());

        ledgerTable.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    Invoice inv = getSelectedLedgerInvoice();
                    if (inv != null) { activePreviewInvoice = inv; switchPage("INVOICE"); if (paperCanvas != null) paperCanvas.setInvoice(inv); }
                }
            }
        });

        JScrollPane sc = new JScrollPane(ledgerTable); sc.setBorder(new LineBorder(BORDER_LINE, 1));
        sc.getViewport().setBackground(BG_CARD);
        p.add(top, BorderLayout.NORTH); p.add(sc, BorderLayout.CENTER);
        return p;
    }

    // --- 4. INVENTORY & STOCK CONTROL PAGE ---
    private static JPanel createInventoryPage() {
        JPanel p = new JPanel(new BorderLayout(16, 14));
        p.setBackground(BG_MAIN); p.setBorder(new EmptyBorder(22, 26, 22, 26));

        JPanel hdr = new JPanel(new BorderLayout()); hdr.setOpaque(false);
        JLabel h1 = new JLabel("Inventory, Barcode Catalog & Stock Control");
        h1.setFont(new Font("SansSerif", Font.BOLD, 20)); h1.setForeground(TEXT_MAIN);
        PillButton restockBtn = new PillButton("+ Restock Selected", BLUE_PRIMARY, Color.WHITE, BLUE_HOVER, null);
        restockBtn.addActionListener(e -> {
            int r = productTable.getSelectedRow();
            if (r < 0) { JOptionPane.showMessageDialog(frame, "Select a product in the table first."); return; }
            Product pr = products.get(r);
            String ans = JOptionPane.showInputDialog(frame, "Add stock quantity for " + pr.name + ":", "10");
            if (ans != null) {
                try { pr.stockQty += Integer.parseInt(ans.trim()); saveProducts(); refreshAllData(); } catch (Exception ignored) {}
            }
        });
        hdr.add(h1, BorderLayout.WEST); hdr.add(restockBtn, BorderLayout.EAST);

        RoundedBox formCard = new RoundedBox(12, BG_CARD, BORDER_LINE);
        formCard.setPreferredSize(new Dimension(285, 0));
        formCard.setLayout(new BoxLayout(formCard, BoxLayout.Y_AXIS));
        formCard.setBorder(new EmptyBorder(16, 16, 16, 16));

        JLabel fh = new JLabel("Add Product / Scan Barcode");
        fh.setFont(new Font("SansSerif", Font.BOLD, 14)); fh.setForeground(TEXT_MAIN); fh.setAlignmentX(Component.LEFT_ALIGNMENT);

        FloatingField pCode = new FloatingField("Barcode / SKU (Scan Here)", "6001087342115", FlatIcon.Kind.BARCODE);
        FloatingField pName = new FloatingField("Product Name", "Cement 50kg", FlatIcon.Kind.LAYERS);
        FloatingField pCost = new FloatingField("Cost Price (MWK)", "18000", FlatIcon.Kind.COIN);
        FloatingField pSell = new FloatingField("Selling Price (MWK)", "22500", FlatIcon.Kind.COIN);
        FloatingField pQty  = new FloatingField("Initial Stock Qty", "50", FlatIcon.Kind.LAYERS);
        FloatingField pMin  = new FloatingField("Low-Stock Alert At", "10", FlatIcon.Kind.LAYERS);
        // Pressing Enter after scanning a new barcode advances smoothly to Product Name
        pCode.addActionListener(e -> pName.requestFocusInWindow());

        JComboBox<TaxCategory> pTax = new JComboBox<>(TaxCategory.values()); pTax.setBackground(Color.WHITE);
        pTax.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34)); pTax.setAlignmentX(Component.LEFT_ALIGNMENT);

        formCard.add(fh); formCard.add(Box.createVerticalStrut(12));
        for (FloatingField f : List.of(pCode, pName, pCost, pSell, pQty, pMin)) {
            f.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44)); f.setAlignmentX(Component.LEFT_ALIGNMENT);
            formCard.add(f); formCard.add(Box.createVerticalStrut(8));
        }
        formCard.add(pTax); formCard.add(Box.createVerticalStrut(12));

        PillButton addProd = new PillButton("Save to Catalog", BLUE_PRIMARY, Color.WHITE, BLUE_HOVER, null);
        addProd.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38)); addProd.setAlignmentX(Component.LEFT_ALIGNMENT);
        addProd.addActionListener(e -> {
            try {
                if (pName.getText().trim().isEmpty()) return;
                products.add(new Product(
                        pCode.getText().trim().isEmpty() ? "SKU-" + (products.size() + 10) : pCode.getText().trim(),
                        pName.getText().trim(),
                        Double.parseDouble(pCost.getText().trim()),
                        Double.parseDouble(pSell.getText().trim()),
                        Integer.parseInt(pQty.getText().trim()),
                        Integer.parseInt(pMin.getText().trim()),
                        (TaxCategory) pTax.getSelectedItem()
                ));
                saveProducts();
                pCode.setText(""); pName.setText(""); pCost.setText(""); pSell.setText(""); pQty.setText(""); pMin.setText("");
                rebuildFullWindow();
            } catch (Exception ex) { JOptionPane.showMessageDialog(frame, "Check numeric Cost, Price, Qty values."); }
        });
        formCard.add(addProd);

        String[] cols = {"Barcode / SKU", "Product Name", "Cost (MWK)", "Sell (MWK)", "Margin", "Tax", "In Stock", "Alert"};
        productModel = new DefaultTableModel(cols, 0) { @Override public boolean isCellEditable(int r, int c) { return false; } };
        productTable = new JTable(productModel);
        productTable.setRowHeight(36); productTable.setShowVerticalLines(false); productTable.setGridColor(BORDER_LINE);
        productTable.setBackground(BG_CARD); productTable.setForeground(TEXT_MAIN);
        productTable.getTableHeader().setPreferredSize(new Dimension(0, 34));

        JScrollPane sc = new JScrollPane(productTable); sc.setBorder(new LineBorder(BORDER_LINE, 1));
        sc.getViewport().setBackground(BG_CARD);

        p.add(hdr, BorderLayout.NORTH); p.add(formCard, BorderLayout.WEST); p.add(sc, BorderLayout.CENTER);
        return p;
    }

    // --- 5. PURCHASES & INPUT-VAT VAULT PAGE (Supports 2D QR Scan) ---
    private static JPanel createPurchasesPage() {
        JPanel p = new JPanel(new BorderLayout(16, 14));
        p.setBackground(BG_MAIN); p.setBorder(new EmptyBorder(22, 26, 22, 26));

        JPanel hdr = new JPanel(new BorderLayout()); hdr.setOpaque(false);
        JLabel h1 = new JLabel("Supplier Purchases & Input-VAT Claim Vault");
        h1.setFont(new Font("SansSerif", Font.BOLD, 20)); h1.setForeground(TEXT_MAIN);
        purSummaryLbl = new JLabel(); purSummaryLbl.setFont(new Font("SansSerif", Font.BOLD, 13)); purSummaryLbl.setForeground(BLUE_PRIMARY);
        hdr.add(h1, BorderLayout.WEST); hdr.add(purSummaryLbl, BorderLayout.EAST);

        RoundedBox formCard = new RoundedBox(12, BG_CARD, BORDER_LINE);
        formCard.setPreferredSize(new Dimension(295, 0));
        formCard.setLayout(new BoxLayout(formCard, BoxLayout.Y_AXIS));
        formCard.setBorder(new EmptyBorder(16, 16, 16, 16));

        JLabel fh = new JLabel("Log Supplier Bill / Scan QR");
        fh.setFont(new Font("SansSerif", Font.BOLD, 14)); fh.setForeground(TEXT_MAIN); fh.setAlignmentX(Component.LEFT_ALIGNMENT);

        FloatingField sRef  = new FloatingField("Scan MRA QR / EIS Ref", "Scan receipt QR or type Ref", FlatIcon.Kind.BARCODE);
        FloatingField sName = new FloatingField("Supplier Name*", "Shayona Cement", FlatIcon.Kind.BUILDING);
        FloatingField sTin  = new FloatingField("Supplier TIN*", "30088112", FlatIcon.Kind.HASH);
        FloatingField sDesc = new FloatingField("Description*", "Stock / Rent / Fuel", FlatIcon.Kind.LAYERS);
        FloatingField sAmt  = new FloatingField("Subtotal (Excl. VAT)", "100000", FlatIcon.Kind.COIN);

        // If user scans a full MRA QR URL with a 2D scanner, extract ref= and tin= automatically
        sRef.addActionListener(e -> {
            String raw = sRef.getText().trim();
            if (raw.contains("ref=")) {
                String ref = extractQueryParam(raw, "ref");
                String tin = extractQueryParam(raw, "tin");
                if (!ref.isEmpty()) sRef.setText(ref);
                if (!tin.isEmpty()) sTin.setText(tin);
            }
            sName.requestFocusInWindow();
        });

        JComboBox<String> sCat = new JComboBox<>(new String[]{"Stock Purchase", "Operating Expense"}); sCat.setBackground(Color.WHITE);
        sCat.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34)); sCat.setAlignmentX(Component.LEFT_ALIGNMENT);

        JCheckBox eisOk = new JCheckBox("MRA EIS Verified (Claim 17.5% Input VAT)");
        eisOk.setSelected(true); eisOk.setOpaque(false); eisOk.setForeground(TEXT_MAIN);
        eisOk.setFont(new Font("SansSerif", Font.BOLD, 11)); eisOk.setAlignmentX(Component.LEFT_ALIGNMENT);

        formCard.add(fh); formCard.add(Box.createVerticalStrut(12));
        for (FloatingField f : List.of(sRef, sName, sTin, sDesc, sAmt)) {
            f.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44)); f.setAlignmentX(Component.LEFT_ALIGNMENT);
            formCard.add(f); formCard.add(Box.createVerticalStrut(8));
        }
        formCard.add(sCat); formCard.add(Box.createVerticalStrut(8));
        formCard.add(eisOk); formCard.add(Box.createVerticalStrut(12));

        PillButton logBtn = new PillButton("Record Purchase & Input VAT", BLUE_PRIMARY, Color.WHITE, BLUE_HOVER, null);
        logBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38)); logBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        logBtn.addActionListener(e -> {
            try {
                if (sName.getText().trim().isEmpty()) return;
                double sub = Double.parseDouble(sAmt.getText().trim());
                Purchase pur = new Purchase();
                pur.id = "PUR-" + (purchases.size() + 501);
                pur.date = LocalDate.now().toString();
                pur.supplierName = sName.getText().trim();
                pur.supplierTin = sTin.getText().trim();
                pur.supplierFiscalRef = sRef.getText().trim();
                pur.description = sDesc.getText().trim();
                pur.category = (String) sCat.getSelectedItem();
                pur.eisVerified = eisOk.isSelected();
                pur.subtotal = sub;
                pur.vatAmount = pur.eisVerified ? sub * 0.175 : 0;
                pur.total = pur.subtotal + pur.vatAmount;
                purchases.add(0, pur);
                savePurchases();
                sRef.setText(""); sName.setText(""); sTin.setText(""); sDesc.setText(""); sAmt.setText("");
                refreshAllData();
            } catch (Exception ex) { JOptionPane.showMessageDialog(frame, "Enter a valid numeric Subtotal."); }
        });
        formCard.add(logBtn);

        String[] cols = {"ID", "Date", "Supplier", "TIN", "Category", "EIS Ref", "Subtotal", "Input VAT (17.5%)", "Total"};
        purchaseModel = new DefaultTableModel(cols, 0) { @Override public boolean isCellEditable(int r, int c) { return false; } };
        JTable purTable = new JTable(purchaseModel);
        purTable.setRowHeight(36); purTable.setShowVerticalLines(false); purTable.setGridColor(BORDER_LINE);
        purTable.setBackground(BG_CARD); purTable.setForeground(TEXT_MAIN);
        purTable.getTableHeader().setPreferredSize(new Dimension(0, 34));

        JScrollPane sc = new JScrollPane(purTable); sc.setBorder(new LineBorder(BORDER_LINE, 1));
        sc.getViewport().setBackground(BG_CARD);

        p.add(hdr, BorderLayout.NORTH); p.add(formCard, BorderLayout.WEST); p.add(sc, BorderLayout.CENTER);
        return p;
    }

    // --- 6. MRA VAT RETURN & Z-REPORT PAGE ---
    private static JPanel createReportsPage() {
        JPanel p = new JPanel(new BorderLayout(0, 14));
        p.setBackground(BG_MAIN); p.setBorder(new EmptyBorder(22, 26, 22, 26));

        JPanel hdr = new JPanel(new BorderLayout()); hdr.setOpaque(false);
        JLabel h1 = new JLabel("MRA Monthly VAT Return & Shift Z-Report");
        h1.setFont(new Font("SansSerif", Font.BOLD, 20)); h1.setForeground(TEXT_MAIN);
        PillButton prt = new PillButton("Print Z-Report / VAT Return", BLUE_PRIMARY, Color.WHITE, BLUE_HOVER, null);
        prt.addActionListener(e -> printTextReport(vatReportArea.getText()));
        hdr.add(h1, BorderLayout.WEST); hdr.add(prt, BorderLayout.EAST);

        vatReportArea = new JTextArea();
        vatReportArea.setEditable(false);
        vatReportArea.setFont(new Font("Monospaced", Font.PLAIN, 13));
        vatReportArea.setBackground(BG_CARD); vatReportArea.setForeground(TEXT_MAIN);
        vatReportArea.setBorder(new EmptyBorder(20, 20, 20, 20));

        JScrollPane sc = new JScrollPane(vatReportArea); sc.setBorder(new LineBorder(BORDER_LINE, 1));
        p.add(hdr, BorderLayout.NORTH); p.add(sc, BorderLayout.CENTER);
        return p;
    }

    // --- 7. EIS SETUP, TERMINAL ACTIVATION & EXCEL BRIDGE ---
    private static JPanel createSettingsPage() {
        JPanel p = new JPanel(new BorderLayout(0, 14));
        p.setBackground(BG_MAIN); p.setBorder(new EmptyBorder(22, 26, 22, 26));

        JLabel h1 = new JLabel("MRA EIS Integration, Terminal Activation & Excel Bridge");
        h1.setFont(new Font("SansSerif", Font.BOLD, 20)); h1.setForeground(TEXT_MAIN);

        JPanel grid = new JPanel(new GridLayout(1, 2, 16, 0)); grid.setOpaque(false);

        RoundedBox left = new RoundedBox(12, BG_CARD, BORDER_LINE);
        left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS)); left.setBorder(new EmptyBorder(18, 18, 18, 18));

        FloatingField sName = new FloatingField("Business Name", "", FlatIcon.Kind.BUILDING); sName.setText(config.getProperty("sellerName", "Malawi Traders Ltd"));
        FloatingField sTin  = new FloatingField("Seller TIN", "", FlatIcon.Kind.HASH); sTin.setText(config.getProperty("sellerTin", "30001234"));
        FloatingField sSite = new FloatingField("Site / Branch ID", "", FlatIcon.Kind.BUILDING); sSite.setText(config.getProperty("siteId", "SITE-01"));
        FloatingField sAddr = new FloatingField("Business Address", "", FlatIcon.Kind.BUILDING); sAddr.setText(config.getProperty("sellerAddr", "Area 3, Lilongwe"));
        JComboBox<String> sMode = new JComboBox<>(new String[]{"SIMULATOR", "SANDBOX", "PROD"});
        sMode.setSelectedItem(config.getProperty("apiMode", "SIMULATOR")); sMode.setBackground(Color.WHITE);
        sMode.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34)); sMode.setAlignmentX(Component.LEFT_ALIGNMENT);

        for (FloatingField f : List.of(sName, sTin, sSite, sAddr)) {
            f.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44)); f.setAlignmentX(Component.LEFT_ALIGNMENT);
            left.add(f); left.add(Box.createVerticalStrut(8));
        }
        left.add(sMode); left.add(Box.createVerticalStrut(10));
        PillButton saveBtn = new PillButton("Save Profile & Mode", BLUE_PRIMARY, Color.WHITE, BLUE_HOVER, null);
        saveBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        saveBtn.addActionListener(e -> {
            config.setProperty("sellerName", sName.getText().trim());
            config.setProperty("sellerTin", sTin.getText().trim());
            config.setProperty("siteId", sSite.getText().trim());
            config.setProperty("sellerAddr", sAddr.getText().trim());
            config.setProperty("apiMode", (String) sMode.getSelectedItem());
            saveConfig(); rebuildFullWindow();
            JOptionPane.showMessageDialog(frame, "Saved Taxpayer & MRA Mode settings!");
        });
        left.add(saveBtn); left.add(Box.createVerticalStrut(18));

        FloatingField sTac = new FloatingField("Terminal Activation Code (TAC)", "ABCD-EFGH-1234", FlatIcon.Kind.HASH);
        sTac.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44)); sTac.setAlignmentX(Component.LEFT_ALIGNMENT);
        PillButton actBtn = new PillButton("Activate Terminal (TAC -> Bearer + HMAC)", BG_SEGMENT, TEXT_MAIN, BORDER_LINE, BORDER_LINE);
        actBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        actBtn.addActionListener(e -> {
            String tac = sTac.getText().trim();
            if (tac.isEmpty()) { JOptionPane.showMessageDialog(frame, "Enter TAC from dev-eis-portal.mra.mw"); return; }
            try {
                String msg = taxClient.activateTerminal(tac);
                rebuildFullWindow();
                JOptionPane.showMessageDialog(frame, msg);
            } catch (Exception ex) { JOptionPane.showMessageDialog(frame, "Activation Error: " + ex.getMessage()); }
        });
        JLabel tInfo = new JLabel("Terminal: " + config.getProperty("terminalId", "Not activated (Simulator ready)"));
        tInfo.setFont(new Font("SansSerif", Font.PLAIN, 11)); tInfo.setForeground(TEXT_MUTED); tInfo.setAlignmentX(Component.LEFT_ALIGNMENT);
        left.add(sTac); left.add(Box.createVerticalStrut(8)); left.add(actBtn); left.add(Box.createVerticalStrut(8)); left.add(tInfo);

        RoundedBox right = new RoundedBox(12, BG_CARD, BORDER_LINE);
        right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS)); right.setBorder(new EmptyBorder(18, 18, 18, 18));
        JLabel exH = new JLabel("Excel / Legacy POS CSV Bridge");
        exH.setFont(new Font("SansSerif", Font.BOLD, 15)); exH.setForeground(TEXT_MAIN); exH.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel exD = new JLabel("<html>Import daily sales exported from Microsoft Excel (.csv), batch-fiscalize with MRA EIS, or export full VAT & debtor reports.</html>");
        exD.setFont(new Font("SansSerif", Font.PLAIN, 12)); exD.setForeground(TEXT_MUTED); exD.setAlignmentX(Component.LEFT_ALIGNMENT);

        PillButton bSamp = new PillButton("1. Create Sample Excel CSV", BG_SEGMENT, TEXT_MAIN, BORDER_LINE, BORDER_LINE);
        bSamp.setAlignmentX(Component.LEFT_ALIGNMENT); bSamp.addActionListener(e -> createSampleCsv());
        PillButton bImp  = new PillButton("2. Import & Fiscalize Excel CSV", BLUE_PRIMARY, Color.WHITE, BLUE_HOVER, null);
        bImp.setAlignmentX(Component.LEFT_ALIGNMENT); bImp.addActionListener(e -> importSalesCsv());
        PillButton bExp  = new PillButton("3. Export Full Ledger to CSV", BG_SEGMENT, TEXT_MAIN, BORDER_LINE, BORDER_LINE);
        bExp.setAlignmentX(Component.LEFT_ALIGNMENT); bExp.addActionListener(e -> exportLedgerCsv());

        right.add(exH); right.add(Box.createVerticalStrut(8)); right.add(exD); right.add(Box.createVerticalStrut(18));
        right.add(bSamp); right.add(Box.createVerticalStrut(10));
        right.add(bImp); right.add(Box.createVerticalStrut(10));
        right.add(bExp);

        grid.add(left); grid.add(right);
        p.add(h1, BorderLayout.NORTH); p.add(grid, BorderLayout.CENTER);
        return p;
    }

    // --- BUSINESS WORKFLOWS ---
    private static void switchPage(String name) {
        activePage = name;
        pageCards.show(pageHolder, name);
        navDash.setActive("DASHBOARD".equals(name));
        navInv.setActive("INVOICE".equals(name));
        navTx.setActive("TRANSACTIONS".equals(name));
        navStock.setActive("INVENTORY".equals(name));
        navPur.setActive("PURCHASES".equals(name));
        navRep.setActive("REPORTS".equals(name));
        navSet.setActive("SETTINGS".equals(name));
    }

    private static void syncDraftToPreview() {
        Invoice draft = new Invoice();
        draft.docType = draftDocType;
        draft.localId = fInvNumber != null && !fInvNumber.getText().trim().isEmpty()
                ? fInvNumber.getText().trim() : (draftDocType == DocType.QUOTE ? "QT-" : "INV-") + (ledger.size() + 1001);
        draft.issueDate = fIssueDate != null ? fIssueDate.getText().trim() : LocalDate.now().toString();
        draft.dueDate = LocalDate.now().plusDays(14).toString();
        draft.isoTimestamp = Instant.now().toString();
        draft.buyerName = fBuyerName != null && !fBuyerName.getText().trim().isEmpty() ? fBuyerName.getText().trim() : "Walk-in Customer";
        draft.buyerTin = fBuyerTin != null ? fBuyerTin.getText().trim() : "";
        draft.paymentMethod = fPayMethod != null ? (String) fPayMethod.getSelectedItem() : "Cash";

        for (ItemRowControl r : draftItemRows) {
            String nm = r.nameField.getText().trim();
            int q = parseIntSafe(r.qtyField.getText().trim(), 1);
            double pr = parseDoubleSafe(r.priceField.getText().trim(), 0.0);
            TaxCategory tx = (TaxCategory) r.taxBox.getSelectedItem();
            draft.items.add(new LineItem(r.productCode, nm.isEmpty() ? "Item" : nm, q, r.costPrice, pr, tx));
        }
        if (discountCheck != null && discountCheck.isSelected() && fDiscount != null) {
            draft.discountAmount = parseDoubleSafe(fDiscount.getText().trim(), 0.0);
        }
        draft.recalculate();
        boolean paidNow = fPayTerms == null || fPayTerms.getSelectedIndex() == 0;
        draft.amountPaid = (draftDocType == DocType.QUOTE || !paidNow) ? 0.0 : draft.grandTotal;
        draft.recalculate();

        activePreviewInvoice = draft;
        if (paperCanvas != null) paperCanvas.setInvoice(draft);
        if (jsonPreviewArea != null) jsonPreviewArea.setText(draft.toMraJsonPayload());
    }

    private static void issueCurrentDraft() {
        syncDraftToPreview();
        if (fBuyerName.getText().trim().isEmpty()) {
            JOptionPane.showMessageDialog(frame, "Enter a Buyer Name first."); return;
        }
        Invoice inv = activePreviewInvoice;
        if (inv.docType == DocType.INVOICE) deductStockForInvoice(inv);
        taxClient.submitOrQueue(inv);

        ledger.add(0, inv);
        saveLedger(); saveProducts();
        refreshAllData();
        if (paperCanvas != null) paperCanvas.setInvoice(inv);
        if (jsonPreviewArea != null) jsonPreviewArea.setText(inv.toMraJsonPayload());
        fInvNumber.setText((draftDocType == DocType.QUOTE ? "QT-" : "INV-") + (ledger.size() + 1001));

        JOptionPane.showMessageDialog(frame,
                inv.docType + " " + inv.localId + " saved!\nMRA Status: " + inv.status + "\nFiscal Ref: " + inv.fiscalRef);
        if (fBarcode != null) SwingUtilities.invokeLater(() -> fBarcode.requestFocusInWindow());
    }

    private static void deductStockForInvoice(Invoice inv) {
        for (LineItem it : inv.items) {
            for (Product pr : products) {
                if (pr.code.equalsIgnoreCase(it.productCode) || pr.name.equalsIgnoreCase(it.name)) {
                    pr.stockQty = Math.max(0, pr.stockQty - it.qty);
                    break;
                }
            }
        }
    }

    private static void recordPaymentOnSelected() {
        Invoice inv = getSelectedLedgerInvoice();
        if (inv == null) { JOptionPane.showMessageDialog(frame, "Select an invoice in the table first."); return; }
        if (inv.docType == DocType.QUOTE) { JOptionPane.showMessageDialog(frame, "Convert Quotation to an Invoice first."); return; }
        if (inv.balanceDue() <= 0.01) { JOptionPane.showMessageDialog(frame, "This invoice is already PAID in full."); return; }

        String amtStr = JOptionPane.showInputDialog(frame,
                String.format("Balance Due: MWK %,.2f\nEnter payment received (MWK):", inv.balanceDue()),
                String.format("%.2f", inv.balanceDue()));
        if (amtStr == null) return;
        try {
            double pay = Double.parseDouble(amtStr.trim());
            if (pay <= 0) return;
            inv.amountPaid = Math.min(inv.grandTotal, inv.amountPaid + pay);
            inv.recalculate();
            saveLedger();
            refreshAllData();
        } catch (Exception ex) { JOptionPane.showMessageDialog(frame, "Invalid amount."); }
    }

    private static void convertSelectedQuote() {
        Invoice q = getSelectedLedgerInvoice();
        if (q == null || q.docType != DocType.QUOTE) {
            JOptionPane.showMessageDialog(frame, "Select a QUOTE row in the table to convert."); return;
        }
        q.docType = DocType.INVOICE;
        q.localId = q.localId.replace("QT-", "INV-");
        q.issueDate = LocalDate.now().toString();
        q.isoTimestamp = Instant.now().toString();
        deductStockForInvoice(q);
        taxClient.submitOrQueue(q);
        saveLedger(); saveProducts();
        refreshAllData();
        JOptionPane.showMessageDialog(frame, "Converted to Fiscal Invoice " + q.localId + " (" + q.fiscalRef + ")");
    }

    private static void syncOfflineQueue() {
        if (taxClient.offlineSimulated) {
            JOptionPane.showMessageDialog(frame, "Click the Offline pill in the sidebar to go back Online first."); return;
        }
        int synced = 0;
        for (Invoice inv : ledger) {
            if (inv.status == SyncStatus.QUEUED_OFFLINE) {
                try { taxClient.submitToMra(inv); synced++; } catch (Exception ignored) { break; }
            }
        }
        saveLedger(); refreshAllData();
        JOptionPane.showMessageDialog(frame, "Synced " + synced + " invoice(s) to MRA EIS!");
    }

    private static void refreshAllData() {
        double grossSales = 0, totalOutputVat = 0, totalCogs = 0, totalDebt = 0;
        double stdSales = 0, zeroSales = 0, exemptSales = 0;
        double cashTot = 0, airtelTot = 0, mpambaTot = 0, bankTot = 0;
        int queuedCount = 0, quoteCount = 0;

        if (ledgerModel != null) ledgerModel.setRowCount(0);
        for (Invoice i : ledger) {
            if (i.docType == DocType.INVOICE) {
                grossSales += i.grandTotal;
                totalOutputVat += i.vatAmount;
                totalCogs += i.totalCogs;
                totalDebt += i.balanceDue();
                if (i.status == SyncStatus.QUEUED_OFFLINE) queuedCount++;

                if ("Airtel Money".equals(i.paymentMethod)) airtelTot += i.amountPaid;
                else if ("TNM Mpamba".equals(i.paymentMethod)) mpambaTot += i.amountPaid;
                else if ("Bank Transfer".equals(i.paymentMethod) || "Card".equals(i.paymentMethod)) bankTot += i.amountPaid;
                else cashTot += i.amountPaid;

                for (LineItem it : i.items) {
                    if (it.tax == TaxCategory.STANDARD_17_5) stdSales += it.lineSub();
                    else if (it.tax == TaxCategory.ZERO_RATED) zeroSales += it.lineSub();
                    else exemptSales += it.lineSub();
                }
            } else {
                quoteCount++;
            }
            if (ledgerModel != null) {
                ledgerModel.addRow(new Object[]{
                        i.localId, i.docType, i.issueDate, i.buyerName,
                        String.format("%,.2f", i.grandTotal), String.format("%,.2f", i.amountPaid),
                        String.format("%,.2f", i.balanceDue()),
                        i.docType == DocType.QUOTE ? "QUOTE" : i.payStatus.name(),
                        i.status.name(), i.fiscalRef
                });
            }
        }
        applyLedgerFilter();

        double purTotal = 0, inputVat = 0, opExpenses = 0;
        if (purchaseModel != null) purchaseModel.setRowCount(0);
        for (Purchase p : purchases) {
            purTotal += p.total;
            inputVat += p.vatAmount;
            if ("Operating Expense".equals(p.category)) opExpenses += p.subtotal;
            if (purchaseModel != null) {
                purchaseModel.addRow(new Object[]{
                        p.id, p.date, p.supplierName, p.supplierTin, p.category,
                        p.supplierFiscalRef, String.format("%,.2f", p.subtotal),
                        String.format("%,.2f", p.vatAmount), String.format("%,.2f", p.total)
                });
            }
        }

        int lowStockCount = 0;
        StringBuilder lowNames = new StringBuilder();
        if (productModel != null) productModel.setRowCount(0);
        for (Product pr : products) {
            boolean low = pr.stockQty <= pr.reorderLevel;
            if (low) { lowStockCount++; if (lowNames.length() > 0) lowNames.append(", "); lowNames.append(pr.name); }
            double margin = pr.sellPrice > 0 ? ((pr.sellPrice - pr.costPrice) / pr.sellPrice) * 100.0 : 0;
            if (productModel != null) {
                productModel.addRow(new Object[]{
                        pr.code, pr.name, String.format("%,.2f", pr.costPrice), String.format("%,.2f", pr.sellPrice),
                        String.format("%.1f%%", margin), pr.tax.shortLabel, pr.stockQty, low ? "LOW STOCK!" : "OK"
                });
            }
        }

        double netVatPayable = totalOutputVat - inputVat;
        double estNetProfit = (grossSales - totalOutputVat) - totalCogs - opExpenses;

        if (dashSalesLbl != null)  dashSalesLbl.setText(String.format("MWK %,.2f", grossSales));
        if (dashProfitLbl != null) dashProfitLbl.setText(String.format("MWK %,.2f", estNetProfit));
        if (dashVatLbl != null)    dashVatLbl.setText(String.format("MWK %,.2f", netVatPayable));
        if (dashDebtLbl != null)   dashDebtLbl.setText(String.format("MWK %,.2f", totalDebt));

        if (dashShiftLbl != null) {
            dashShiftLbl.setText(String.format(
                    "<html>Cash Collected: <b>MWK %,.2f</b><br><br>" +
                    "Airtel Money: <b>MWK %,.2f</b><br><br>" +
                    "TNM Mpamba: <b>MWK %,.2f</b><br><br>" +
                    "Bank / Card: <b>MWK %,.2f</b></html>",
                    cashTot, airtelTot, mpambaTot, bankTot));
        }
        if (dashAlertLbl != null) {
            dashAlertLbl.setText(String.format(
                    "<html>Pending MRA Offline Sync: <b>%d</b> invoice(s)<br><br>" +
                    "Low Stock Warnings: <b>%d</b> (%s)<br><br>" +
                    "Open Quotations: <b>%d</b><br><br>" +
                    "Verified Input VAT Claim: <b>MWK %,.2f</b></html>",
                    queuedCount, lowStockCount, lowStockCount == 0 ? "All healthy" : lowNames.toString(), quoteCount, inputVat));
        }
        if (purSummaryLbl != null) {
            purSummaryLbl.setText(String.format("Input VAT Claimable: MWK %,.2f   |   Net VAT Due: MWK %,.2f", inputVat, netVatPayable));
        }
        if (vatReportArea != null) {
            vatReportArea.setText(String.format(
                    "============================================================\n" +
                    "       MRA MONTHLY VAT RETURN & SHIFT Z-REPORT              \n" +
                    "============================================================\n" +
                    "Taxpayer   : %s (TIN: %s)\n" +
                    "Site/Branch: %s\n" +
                    "Generated  : %s\n\n" +
                    "--- 1. OUTPUT VAT (SALES) ----------------------------------\n" +
                    "Standard-Rated Sales (Excl. VAT) : MWK %,.2f\n" +
                    "Zero-Rated Supplies (0%%)         : MWK %,.2f\n" +
                    "Exempt Supplies                  : MWK %,.2f\n" +
                    "TOTAL OUTPUT VAT (17.5%%)         : MWK %,.2f\n\n" +
                    "--- 2. INPUT VAT (VERIFIED SUPPLIER PURCHASES) -------------\n" +
                    "Total Purchases & Expenses       : MWK %,.2f\n" +
                    "VERIFIED INPUT VAT CLAIMABLE     : MWK %,.2f\n\n" +
                    "--- 3. NET VAT POSITION ------------------------------------\n" +
                    "NET VAT PAYABLE TO MRA           : MWK %,.2f\n\n" +
                    "--- 4. SHIFT PAYMENT RECONCILIATION ------------------------\n" +
                    "Cash Received                    : MWK %,.2f\n" +
                    "Airtel Money                     : MWK %,.2f\n" +
                    "TNM Mpamba                       : MWK %,.2f\n" +
                    "Bank Transfer / Card             : MWK %,.2f\n" +
                    "Unpaid Credit Receivables        : MWK %,.2f\n" +
                    "Pending Offline Sync             : %d invoice(s)\n" +
                    "============================================================",
                    config.getProperty("sellerName", "Malawi Traders Ltd"), config.getProperty("sellerTin", "30001234"),
                    config.getProperty("siteId", "SITE-01"), LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")),
                    stdSales, zeroSales, exemptSales, totalOutputVat,
                    purTotal, inputVat, netVatPayable,
                    cashTot, airtelTot, mpambaTot, bankTot, totalDebt, queuedCount));
        }
    }

    private static void applyLedgerFilter() {
        if (ledgerSorter == null) return;
        List<RowFilter<Object, Object>> fs = new ArrayList<>();
        if (!txSearch.isEmpty()) fs.add(RowFilter.regexFilter("(?i)" + Pattern.quote(txSearch)));
        if ("PAID".equals(txFilterMode)) fs.add(RowFilter.regexFilter("^PAID$", 7));
        else if ("DEBTORS".equals(txFilterMode)) fs.add(RowFilter.regexFilter("^(UNPAID|PARTIAL)$", 7));
        else if ("QUOTES".equals(txFilterMode)) fs.add(RowFilter.regexFilter("^QUOTE$", 1));
        else if ("QUEUED".equals(txFilterMode)) fs.add(RowFilter.regexFilter("^QUEUED_OFFLINE$", 8));
        ledgerSorter.setRowFilter(fs.isEmpty() ? null : RowFilter.andFilter(fs));
    }

    private static Invoice getSelectedLedgerInvoice() {
        if (ledgerTable == null || ledgerTable.getSelectedRow() < 0) return null;
        return ledger.get(ledgerTable.convertRowIndexToModel(ledgerTable.getSelectedRow()));
    }

    private static int countQueued() {
        int q = 0; for (Invoice i : ledger) if (i.status == SyncStatus.QUEUED_OFFLINE) q++; return q;
    }

    // --- PRINTING & EXCEL CSV ---
    private static void printInvoice(Invoice inv, int paperWidth) {
        if (inv == null) return;
        PrinterJob job = PrinterJob.getPrinterJob();
        job.setJobName("TaxBridge " + inv.localId);
        job.setPrintable((g, pf, p) -> {
            if (p > 0) return Printable.NO_SUCH_PAGE;
            Graphics2D g2 = (Graphics2D) g;
            g2.translate(pf.getImageableX() + 12, pf.getImageableY() + 12);
            InvoicePaperCanvas.drawSheetContent(g2, inv, paperWidth);
            return Printable.PAGE_EXISTS;
        });
        if (job.printDialog()) {
            try { job.print(); } catch (PrinterException ex) { JOptionPane.showMessageDialog(frame, ex.getMessage()); }
        }
    }

    private static void printTextReport(String txt) {
        PrinterJob job = PrinterJob.getPrinterJob();
        job.setPrintable((g, pf, p) -> {
            if (p > 0) return Printable.NO_SUCH_PAGE;
            Graphics2D g2 = (Graphics2D) g;
            g2.setFont(new Font("Monospaced", Font.PLAIN, 10));
            int y = (int) pf.getImageableY() + 20;
            for (String line : txt.split("\n")) { g2.drawString(line, (int) pf.getImageableX() + 20, y); y += 14; }
            return Printable.PAGE_EXISTS;
        });
        if (job.printDialog()) { try { job.print(); } catch (PrinterException ignored) {} }
    }

    private static void createSampleCsv() {
        Path sample = Paths.get("sample_excel_sales.csv");
        String csv = "BuyerName,BuyerTIN,ItemDescription,Qty,UnitPriceMWK,TaxType\n" +
                "Lilongwe Hardware Ltd,30048192,Portland Cement 50kg,10,22500,STANDARD_17_5\n" +
                "Kamuzu Pharmacy,30119402,Paracetamol 100s Box,5,4500,EXEMPT\n";
        try { Files.writeString(sample, csv, StandardCharsets.UTF_8); JOptionPane.showMessageDialog(frame, "Created " + sample.toAbsolutePath()); }
        catch (IOException ex) { JOptionPane.showMessageDialog(frame, ex.getMessage()); }
    }

    private static void importSalesCsv() {
        JFileChooser jc = new JFileChooser(new File("."));
        if (jc.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) return;
        int n = 0;
        try (BufferedReader br = Files.newBufferedReader(jc.getSelectedFile().toPath(), StandardCharsets.UTF_8)) {
            String line; boolean hdr = true;
            while ((line = br.readLine()) != null) {
                if (hdr) { hdr = false; continue; }
                String[] p = line.split(",", -1);
                if (p.length < 6) continue;
                Invoice inv = new Invoice();
                inv.localId = "INV-" + (ledger.size() + 1001);
                inv.issueDate = LocalDate.now().toString(); inv.dueDate = LocalDate.now().plusDays(14).toString();
                inv.isoTimestamp = Instant.now().toString(); inv.paymentMethod = "Cash";
                inv.buyerName = p[0].trim(); inv.buyerTin = p[1].trim();
                inv.items.add(new LineItem("", p[2].trim(), Integer.parseInt(p[3].trim()), 0, Double.parseDouble(p[4].trim()), TaxCategory.valueOf(p[5].trim())));
                inv.recalculate(); inv.amountPaid = inv.grandTotal; inv.recalculate();
                deductStockForInvoice(inv);
                taxClient.submitOrQueue(inv);
                ledger.add(0, inv); n++;
            }
            saveLedger(); saveProducts(); refreshAllData();
            JOptionPane.showMessageDialog(frame, "Imported & processed " + n + " Excel rows!");
        } catch (Exception ex) { JOptionPane.showMessageDialog(frame, "CSV Error: " + ex.getMessage()); }
    }

    private static void exportLedgerCsv() {
        JFileChooser jc = new JFileChooser(new File(".")); jc.setSelectedFile(new File("taxbridge_export.csv"));
        if (jc.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) return;
        List<String> lines = new ArrayList<>();
        lines.add("DocID,Type,Date,Buyer,TIN,Subtotal,VAT,GrandTotal,Paid,Balance,PayStatus,MRAStatus,FiscalRef");
        for (Invoice i : ledger) {
            lines.add(String.join(",", i.localId, i.docType.name(), i.issueDate, "\"" + i.buyerName + "\"", i.buyerTin,
                    String.format("%.2f", i.subtotal), String.format("%.2f", i.vatAmount), String.format("%.2f", i.grandTotal),
                    String.format("%.2f", i.amountPaid), String.format("%.2f", i.balanceDue()),
                    i.payStatus.name(), i.status.name(), i.fiscalRef));
        }
        try { Files.write(jc.getSelectedFile().toPath(), lines, StandardCharsets.UTF_8); } catch (IOException ignored) {}
    }

    // --- DISK STORAGE ---
    private static void loadConfig() {
        if (Files.exists(CONFIG_FILE)) try (InputStream in = Files.newInputStream(CONFIG_FILE)) { config.load(in); } catch (IOException ignored) {}
    }
    private static void saveConfig() {
        try (OutputStream out = Files.newOutputStream(CONFIG_FILE)) { config.store(out, "TaxBridge OS"); } catch (IOException ignored) {}
    }
    private static void loadProducts() {
        if (Files.exists(PRODUCTS_FILE)) {
            try {
                for (String l : Files.readAllLines(PRODUCTS_FILE, StandardCharsets.UTF_8)) {
                    String[] p = l.split("\\|", -1);
                    if (p.length >= 7) products.add(new Product(p[0], p[1], Double.parseDouble(p[2]), Double.parseDouble(p[3]),
                            Integer.parseInt(p[4]), Integer.parseInt(p[5]), TaxCategory.valueOf(p[6])));
                }
            } catch (Exception ignored) {}
        }
        if (products.isEmpty()) {
            products.add(new Product("CEM-050", "Portland Cement 50kg", 18500, 22500, 45, 10, TaxCategory.STANDARD_17_5));
            products.add(new Product("IRN-28G", "Galvanized Iron Sheet 3m", 11000, 14500, 8, 12, TaxCategory.STANDARD_17_5));
            products.add(new Product("MED-100", "Paracetamol 100s Box", 3100, 4500, 30, 10, TaxCategory.EXEMPT));
            products.add(new Product("SOL-15W", "Solar LED Kit 15W", 12000, 18000, 18, 5, TaxCategory.ZERO_RATED));
            saveProducts();
        }
    }
    private static void saveProducts() {
        List<String> ls = new ArrayList<>();
        for (Product p : products) ls.add(String.join("|", p.code, p.name.replace("|", "-"),
                String.valueOf(p.costPrice), String.valueOf(p.sellPrice), String.valueOf(p.stockQty), String.valueOf(p.reorderLevel), p.tax.name()));
        try { Files.write(PRODUCTS_FILE, ls, StandardCharsets.UTF_8); } catch (IOException ignored) {}
    }
    private static void loadPurchases() {
        if (!Files.exists(PURCHASES_FILE)) return;
        try {
            for (String l : Files.readAllLines(PURCHASES_FILE, StandardCharsets.UTF_8)) {
                String[] p = l.split("\\|", -1);
                if (p.length < 9) continue;
                Purchase pur = new Purchase();
                pur.id = p[0]; pur.date = p[1]; pur.supplierName = p[2]; pur.supplierTin = p[3];
                pur.supplierFiscalRef = p[4]; pur.description = p[5]; pur.category = p[6];
                pur.subtotal = Double.parseDouble(p[7]); pur.eisVerified = Boolean.parseBoolean(p[8]);
                pur.vatAmount = pur.eisVerified ? pur.subtotal * 0.175 : 0; pur.total = pur.subtotal + pur.vatAmount;
                purchases.add(pur);
            }
        } catch (Exception ignored) {}
    }
    private static void savePurchases() {
        List<String> ls = new ArrayList<>();
        for (Purchase p : purchases) ls.add(String.join("|", p.id, p.date, p.supplierName.replace("|", "-"),
                p.supplierTin, p.supplierFiscalRef, p.description.replace("|", "-"), p.category,
                String.valueOf(p.subtotal), String.valueOf(p.eisVerified)));
        try { Files.write(PURCHASES_FILE, ls, StandardCharsets.UTF_8); } catch (IOException ignored) {}
    }
    private static void loadLedger() {
        if (!Files.exists(LEDGER_FILE)) return;
        try {
            for (String l : Files.readAllLines(LEDGER_FILE, StandardCharsets.UTF_8)) {
                String[] p = l.split("\\|", -1);
                if (p.length < 13) continue;
                Invoice i = new Invoice();
                i.localId = p[0]; i.docType = DocType.valueOf(p[1]); i.issueDate = p[2]; i.dueDate = p[3];
                i.buyerName = p[4]; i.buyerTin = p[5]; i.paymentMethod = p[6];
                for (String seg : p[7].split(";")) {
                    String[] f = seg.split("~");
                    if (f.length == 6) i.items.add(new LineItem(f[0], f[1], Integer.parseInt(f[2]),
                            Double.parseDouble(f[3]), Double.parseDouble(f[4]), TaxCategory.valueOf(f[5])));
                }
                i.discountAmount = Double.parseDouble(p[8]); i.amountPaid = Double.parseDouble(p[9]);
                i.status = SyncStatus.valueOf(p[10]); i.fiscalRef = p[11]; i.qrPayload = p[12];
                i.recalculate(); ledger.add(i);
            }
        } catch (Exception ignored) {}
    }
    private static void saveLedger() {
        List<String> ls = new ArrayList<>();
        for (Invoice i : ledger) {
            StringBuilder itStr = new StringBuilder();
            for (int k = 0; k < i.items.size(); k++) {
                LineItem it = i.items.get(k); if (k > 0) itStr.append(";");
                itStr.append(it.productCode).append("~").append(it.name.replace("~", "-").replace(";", ","))
                     .append("~").append(it.qty).append("~").append(it.costPrice).append("~").append(it.unitPrice).append("~").append(it.tax.name());
            }
            ls.add(String.join("|", i.localId, i.docType.name(), i.issueDate, i.dueDate, i.buyerName.replace("|", "-"),
                    i.buyerTin, i.paymentMethod, itStr.toString(), String.valueOf(i.discountAmount),
                    String.valueOf(i.amountPaid), i.status.name(), i.fiscalRef, i.qrPayload));
        }
        try { Files.write(LEDGER_FILE, ls, StandardCharsets.UTF_8); } catch (IOException ignored) {}
    }

    // --- HELPERS ---
    private static void attachLiveSync(FloatingField... fs) {
        DocumentListener dl = new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { syncDraftToPreview(); }
            @Override public void removeUpdate(DocumentEvent e) { syncDraftToPreview(); }
            @Override public void changedUpdate(DocumentEvent e) { syncDraftToPreview(); }
        };
        for (FloatingField f : fs) f.getDocument().addDocumentListener(dl);
    }

    static class ItemRowControl {
        String productCode; double costPrice; boolean guard = false;
        JComboBox<String> productPicker;
        FloatingField nameField, qtyField, priceField;
        JComboBox<TaxCategory> taxBox;

        ItemRowControl(String code, String name, String qty, double cost, String price, TaxCategory t) {
            this.productCode = code; this.costPrice = cost;
            List<String> opts = new ArrayList<>();
            opts.add("Custom / Manual Item...");
            for (Product pr : products) opts.add(pr.code + " — " + pr.name + " (Stock: " + pr.stockQty + ")");
            productPicker = new JComboBox<>(opts.toArray(new String[0]));
            productPicker.setBackground(Color.WHITE);

            nameField  = new FloatingField("Item Name", "Product or service", FlatIcon.Kind.LAYERS); nameField.setText(name);
            qtyField   = new FloatingField("QTY", "1", FlatIcon.Kind.HASH); qtyField.setText(qty);
            priceField = new FloatingField("Unit Price", "0.00", FlatIcon.Kind.COIN); priceField.setText(price);
            taxBox     = new JComboBox<>(TaxCategory.values()); taxBox.setSelectedItem(t); taxBox.setBackground(Color.WHITE);

            productPicker.addActionListener(e -> {
                int idx = productPicker.getSelectedIndex();
                if (idx > 0 && idx - 1 < products.size()) {
                    Product sel = products.get(idx - 1);
                    guard = true;
                    this.productCode = sel.code;
                    this.costPrice = sel.costPrice;
                    nameField.setText(sel.name);
                    priceField.setText(String.valueOf((long) sel.sellPrice));
                    taxBox.setSelectedItem(sel.tax);
                    guard = false;
                    syncDraftToPreview();
                }
            });
            DocumentListener dl = new DocumentListener() {
                void go() { if (!guard) syncDraftToPreview(); }
                @Override public void insertUpdate(DocumentEvent e) { go(); }
                @Override public void removeUpdate(DocumentEvent e) { go(); }
                @Override public void changedUpdate(DocumentEvent e) { go(); }
            };
            nameField.getDocument().addDocumentListener(dl);
            qtyField.getDocument().addDocumentListener(dl);
            priceField.getDocument().addDocumentListener(dl);
            taxBox.addActionListener(e -> { if (!guard) syncDraftToPreview(); });
        }
    }

    private static String extractQueryParam(String url, String key) {
        int q = url.indexOf("?");
        if (q < 0) return "";
        for (String pair : url.substring(q + 1).split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && kv[0].equalsIgnoreCase(key)) return kv[1];
        }
        return "";
    }

    private static String extractJsonString(String json, String key, String def) {
        int idx = json.indexOf("\"" + key + "\"");
        if (idx < 0) return def;
        int col = json.indexOf(":", idx);
        int q1 = json.indexOf("\"", col + 1);
        int q2 = q1 >= 0 ? json.indexOf("\"", q1 + 1) : -1;
        return (q1 >= 0 && q2 > q1) ? json.substring(q1 + 1, q2) : def;
    }
    private static int parseIntSafe(String s, int d) { try { return Math.max(1, Integer.parseInt(s)); } catch (Exception e) { return d; } }
    private static double parseDoubleSafe(String s, double d) { try { return Double.parseDouble(s); } catch (Exception e) { return d; } }
    private static String esc(String s) { return s.replace("\\", "\\\\").replace("\"", "\\\""); }
    private static String truncate(String s, int m) { return s.length() <= m ? s : s.substring(0, m - 2) + ".."; }

    // =========================================================================
    // CUSTOM COMPONENTS
    // =========================================================================
    static class FloatingField extends JTextField {
        private final String label, placeholder; private final FlatIcon.Kind icon;
        FloatingField(String l, String ph, FlatIcon.Kind ik) {
            label = l; placeholder = ph; icon = ik; setOpaque(false);
            setFont(new Font("SansSerif", Font.PLAIN, 12)); setForeground(TEXT_MAIN); setCaretColor(TEXT_MAIN);
            setBorder(new AbstractBorder() {
                @Override public Insets getBorderInsets(Component c) { return new Insets(15, 32, 6, 10); }
                @Override public void paintBorder(Component c, Graphics g, int x, int y, int w, int h) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    boolean f = c.hasFocus();
                    g2.setColor(f ? BLUE_PRIMARY : BORDER_LINE); g2.setStroke(new BasicStroke(f ? 1.5f : 1f));
                    g2.draw(new RoundRectangle2D.Double(x + 0.5, y + 6, w - 1.5, h - 7, 8, 8));
                    g2.setFont(new Font("SansSerif", Font.BOLD, 10));
                    int lw = g2.getFontMetrics().stringWidth(label) + 8;
                    g2.setColor(BG_INPUT); g2.fillRect(x + 10, y, lw, 12);
                    g2.setColor(f ? BLUE_PRIMARY : TEXT_MUTED); g2.drawString(label, x + 14, y + 10);
                    g2.dispose();
                }
            });
            addFocusListener(new FocusAdapter() { @Override public void focusGained(FocusEvent e) { repaint(); } @Override public void focusLost(FocusEvent e) { repaint(); } });
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(BG_INPUT); g2.fill(new RoundRectangle2D.Double(1, 6, getWidth() - 2, getHeight() - 7, 8, 8));
            super.paintComponent(g);
            new FlatIcon(icon, hasFocus() ? BLUE_PRIMARY : TEXT_MUTED, 14).paintIcon(this, g2, 11, (getHeight() + 6) / 2 - 7);
            if (getText().isEmpty() && !hasFocus()) {
                g2.setColor(TEXT_FAINT); g2.setFont(getFont()); g2.drawString(placeholder, 32, (getHeight() + 6) / 2 + 4);
            }
            g2.dispose();
        }
    }

    static class ModernSearchBox extends JPanel {
        JTextField field = new JTextField();
        ModernSearchBox(String ph, String hint) {
            setOpaque(false); setLayout(new BorderLayout(6, 0)); setBorder(new EmptyBorder(4, 10, 4, 8));
            field.setOpaque(false); field.setBorder(null); field.setForeground(TEXT_MAIN); field.setFont(new Font("SansSerif", Font.PLAIN, 12));
            JLabel kbd = new JLabel(hint); kbd.setFont(new Font("SansSerif", Font.BOLD, 10)); kbd.setForeground(TEXT_MUTED);
            add(new JLabel(new FlatIcon(FlatIcon.Kind.SEARCH, TEXT_MUTED, 13)), BorderLayout.WEST);
            add(field, BorderLayout.CENTER); add(kbd, BorderLayout.EAST);
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(BG_CARD); g2.fill(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8));
            g2.setColor(BORDER_LINE); g2.draw(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8));
            g2.dispose(); super.paintComponent(g);
        }
    }

    static class SegmentedPillBar extends JPanel {
        SegmentedPillBar(String[] labels, int activeIdx, java.util.function.IntConsumer onSelect) {
            setOpaque(false); setLayout(new GridLayout(1, labels.length, 4, 0)); setBorder(new EmptyBorder(3, 3, 3, 3));
            for (int i = 0; i < labels.length; i++) {
                final int idx = i; boolean act = (i == activeIdx);
                PillButton b = new PillButton(labels[i], act ? BG_CARD : new Color(0, 0, 0, 0),
                        act ? TEXT_MAIN : TEXT_MUTED, act ? BG_CARD : new Color(0, 0, 0, 12), act ? BORDER_LINE : null);
                b.setFont(new Font("SansSerif", act ? Font.BOLD : Font.PLAIN, 12));
                b.addActionListener(e -> onSelect.accept(idx)); add(b);
            }
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(BG_SEGMENT); g2.fill(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8));
            g2.dispose(); super.paintComponent(g);
        }
    }

    static class SidebarButton extends JButton {
        private boolean active = false, hovered = false; private final FlatIcon.Kind kind;
        SidebarButton(String text, FlatIcon.Kind k, Runnable act) {
            super(text); kind = k; setHorizontalAlignment(SwingConstants.LEFT); setIconTextGap(10);
            setContentAreaFilled(false); setFocusPainted(false); setBorderPainted(false); setOpaque(false);
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 35)); setAlignmentX(Component.LEFT_ALIGNMENT);
            setBorder(new EmptyBorder(7, 10, 7, 10)); setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addActionListener(e -> act.run());
            addMouseListener(new MouseAdapter() { @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); } @Override public void mouseExited(MouseEvent e) { hovered = false; repaint(); } });
        }
        void setActive(boolean a) { active = a; repaint(); }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            if (active || hovered) {
                g2.setColor(active ? BG_CARD : BG_SEGMENT);
                g2.fill(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8));
                if (active) { g2.setColor(BORDER_LINE); g2.draw(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8)); }
            }
            g2.dispose();
            setForeground(active ? TEXT_MAIN : TEXT_MUTED); setFont(new Font("SansSerif", active ? Font.BOLD : Font.PLAIN, 12));
            setIcon(new FlatIcon(kind, active ? TEXT_MAIN : TEXT_MUTED, 14));
            super.paintComponent(g);
        }
    }

    static class ToggleSwitch extends JToggleButton {
        ToggleSwitch(boolean on) {
            super("", on); setPreferredSize(new Dimension(38, 22));
            setContentAreaFilled(false); setFocusPainted(false); setBorderPainted(false); setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(isSelected() ? BLUE_PRIMARY : BORDER_LINE);
            g2.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), 22, 22));
            g2.setColor(Color.WHITE); g2.fillOval(isSelected() ? getWidth() - 19 : 3, 3, 16, 16);
            g2.dispose();
        }
    }

    static class PillButton extends JButton {
        private final Color bg, fg, hover, borderCol; private boolean hovered = false;
        PillButton(String text, Color bg, Color fg, Color hover, Color borderCol) {
            super(text); this.bg = bg; this.fg = fg; this.hover = hover; this.borderCol = borderCol;
            setContentAreaFilled(false); setFocusPainted(false); setBorderPainted(false); setOpaque(false);
            setFont(new Font("SansSerif", Font.BOLD, 12)); setForeground(fg); setBorder(new EmptyBorder(7, 13, 7, 13));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() { @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); } @Override public void mouseExited(MouseEvent e) { hovered = false; repaint(); } });
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(hovered ? hover : bg); g2.fill(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8));
            if (borderCol != null) { g2.setColor(borderCol); g2.draw(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8)); }
            g2.dispose(); setForeground(fg); super.paintComponent(g);
        }
    }

    static class RoundedBox extends JPanel {
        private final int r; private final Color bg, border;
        RoundedBox(int r, Color bg, Color border) { this.r = r; this.bg = bg; this.border = border; setOpaque(false); }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(bg); g2.fill(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, r, r));
            g2.setColor(border); g2.draw(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, r, r));
            g2.dispose(); super.paintComponent(g);
        }
    }

    static class PillStatusRenderer extends JComponent implements TableCellRenderer {
        private String val; private boolean sel;
        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
            val = v == null ? "" : v.toString(); sel = s; return this;
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(sel ? new Color(239, 246, 255) : BG_CARD); g2.fillRect(0, 0, getWidth(), getHeight());
            Color bg = PILL_AMBER_BG, fg = PILL_AMBER_FG;
            if ("PAID".equals(val) || "VALIDATED".equals(val)) { bg = PILL_GREEN_BG; fg = PILL_GREEN_FG; }
            else if ("UNPAID".equals(val)) { bg = PILL_RED_BG; fg = PILL_RED_FG; }
            else if ("QUOTE".equals(val)) { bg = PILL_BLUE_BG; fg = PILL_BLUE_FG; }
            g2.setFont(new Font("SansSerif", Font.BOLD, 10));
            int pw = g2.getFontMetrics().stringWidth(val) + 14, ph = 20, py = (getHeight() - ph) / 2;
            g2.setColor(bg); g2.fill(new RoundRectangle2D.Double(6, py, pw, ph, 10, 10));
            g2.setColor(fg); g2.drawString(val, 13, py + 14);
            g2.dispose();
        }
    }

    static class InvoicePaperCanvas extends JPanel {
        private Invoice inv;
        InvoicePaperCanvas() { setBackground(BG_WELL); setPreferredSize(new Dimension(470, 680)); }
        void setInvoice(Invoice inv) { this.inv = inv; repaint(); }
        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g); if (inv == null) return;
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int sw = Math.min(450, getWidth() - 36), sh = 615, sx = (getWidth() - sw) / 2, sy = 14;
            g2.setColor(new Color(229, 231, 235)); g2.fill(new RoundRectangle2D.Double(sx + 10, sy - 6, sw - 20, sh, 10, 10));
            g2.setColor(Color.WHITE); g2.fill(new RoundRectangle2D.Double(sx, sy, sw, sh, 10, 10));
            g2.setColor(new Color(229, 231, 235)); g2.draw(new RoundRectangle2D.Double(sx, sy, sw, sh, 10, 10));
            g2.translate(sx + 24, sy + 26); drawSheetContent(g2, inv, sw - 48); g2.dispose();
        }

        static void drawSheetContent(Graphics2D g2, Invoice inv, int w) {
            Color dark = new Color(17, 24, 39), muted = new Color(107, 114, 128), line = new Color(229, 231, 235);
            int y = 0;
            g2.setColor(dark); g2.setFont(new Font("SansSerif", Font.BOLD, w < 250 ? 14 : 19));
            g2.drawString(inv.docType == DocType.QUOTE ? "QUOTATION" : "TAX INVOICE", 0, y + 18);
            g2.setColor(muted); g2.setFont(new Font("SansSerif", Font.PLAIN, 10));
            g2.drawString("Doc # " + inv.localId, 0, y + 34);

            if (w >= 260) {
                g2.setColor(TEAL_BADGE); g2.fillOval(w - 38, y, 38, 38);
                g2.setColor(new Color(167, 243, 208)); g2.setStroke(new BasicStroke(2f));
                int cx = w - 19, cy = y + 19;
                g2.drawLine(cx - 7, cy, cx + 7, cy); g2.drawLine(cx, cy - 7, cx, cy + 7);
                g2.setStroke(new BasicStroke(1f));
            }

            y += 54;
            g2.setColor(dark); g2.setFont(new Font("SansSerif", Font.BOLD, 10));
            g2.drawString(truncate(config.getProperty("sellerName", "Malawi Traders Ltd"), 28), 0, y); y += 13;
            g2.setColor(muted); g2.setFont(new Font("SansSerif", Font.PLAIN, 9));
            g2.drawString("TIN: " + config.getProperty("sellerTin", "30001234") + " · " + config.getProperty("siteId", "SITE-01"), 0, y); y += 14;
            g2.drawString("To: " + truncate(inv.buyerName, 26) + (inv.buyerTin.isEmpty() ? "" : " (TIN " + inv.buyerTin + ")"), 0, y); y += 14;
            g2.drawString("Date: " + inv.issueDate + " · " + inv.payStatus + " · " + inv.status, 0, y); y += 18;

            g2.setColor(new Color(249, 250, 251)); g2.fillRect(0, y, w, 20);
            g2.setColor(muted); g2.setFont(new Font("SansSerif", Font.BOLD, 9));
            g2.drawString("Item", 4, y + 14); g2.drawString("Qty", (int)(w * 0.52), y + 14);
            drawRight(g2, "Amount", w - 4, y + 14);
            y += 20;

            for (int i = 0; i < Math.min(inv.items.size(), 6); i++) {
                LineItem it = inv.items.get(i);
                g2.setColor(dark); g2.setFont(new Font("SansSerif", Font.PLAIN, 10));
                g2.drawString(truncate(it.name, w < 250 ? 16 : 24), 4, y + 15);
                g2.drawString(it.qty + " (" + it.tax.shortLabel + ")", (int)(w * 0.52), y + 15);
                drawRight(g2, String.format("%,.2f", it.lineSub()), w - 4, y + 15);
                y += 22; g2.setColor(line); g2.drawLine(0, y, w, y);
            }

            y += 14; int tx = w < 250 ? 0 : (int)(w * 0.45);
            g2.setColor(muted); g2.setFont(new Font("SansSerif", Font.PLAIN, 10));
            g2.drawString("Subtotal", tx, y); drawRight(g2, String.format("MWK %,.2f", inv.subtotal), w - 4, y); y += 15;
            if (inv.discountAmount > 0) {
                g2.drawString("Discount", tx, y); drawRight(g2, String.format("- MWK %,.2f", inv.discountAmount), w - 4, y); y += 15;
            }
            g2.drawString("VAT (17.5%)", tx, y); drawRight(g2, String.format("MWK %,.2f", inv.vatAmount), w - 4, y); y += 18;
            g2.setColor(dark); g2.setFont(new Font("SansSerif", Font.BOLD, 12));
            g2.drawString("Grand Total", tx, y); drawRight(g2, String.format("MWK %,.2f", inv.grandTotal), w - 4, y); y += 18;

            if (inv.balanceDue() > 0.01 && inv.docType == DocType.INVOICE) {
                g2.setColor(PILL_RED_FG); g2.setFont(new Font("SansSerif", Font.BOLD, 10));
                g2.drawString("Balance Due", tx, y); drawRight(g2, String.format("MWK %,.2f", inv.balanceDue()), w - 4, y); y += 16;
            }

            g2.setColor(new Color(249, 250, 251)); g2.fill(new RoundRectangle2D.Double(0, y, w, 22, 6, 6));
            g2.setColor(line); g2.draw(new RoundRectangle2D.Double(0, y, w, 22, 6, 6));
            g2.setColor(muted); g2.setFont(new Font("Monospaced", Font.BOLD, 9));
            g2.drawString("Ref: " + inv.fiscalRef, 6, y + 15);

            y += 32;
            drawQrCode(g2, inv.qrPayload, 0, y, 72);
            g2.setColor(dark); g2.setFont(new Font("SansSerif", Font.BOLD, 10));
            g2.drawString("MRA EIS Verification", 82, y + 16);
            g2.setColor(muted); g2.setFont(new Font("SansSerif", Font.PLAIN, 9));
            g2.drawString("Paid via: " + inv.paymentMethod, 82, y + 32);
            g2.drawString("Scan QR to verify VAT", 82, y + 46);
        }

        private static void drawRight(Graphics2D g2, String s, int rx, int y) { g2.drawString(s, rx - g2.getFontMetrics().stringWidth(s), y); }
        private static void drawQrCode(Graphics2D g2, String payload, int ox, int oy, int size) {
            int grid = 19, cell = size / grid; long seed = payload.hashCode() * 31L + payload.length();
            g2.setColor(new Color(17, 24, 39));
            for (int r = 0; r < grid; r++) for (int c = 0; c < grid; c++) {
                if ((r < 6 && c < 6) || (r < 6 && c >= grid - 6) || (r >= grid - 6 && c < 6)) {
                    int lr = r >= grid - 6 ? r - (grid - 6) : r, lc = c >= grid - 6 ? c - (grid - 6) : c;
                    if (lr == 0 || lr == 5 || lc == 0 || lc == 5 || (lr >= 2 && lr <= 3 && lc >= 2 && lc <= 3)) g2.fillRect(ox + c * cell, oy + r * cell, cell, cell);
                } else {
                    seed = (seed * 6364136223846793005L + 1442695040888963407L);
                    if (((seed >>> 32) & 1) == 1) g2.fillRect(ox + c * cell, oy + r * cell, cell, cell);
                }
            }
        }
    }

    static class FlatIcon implements Icon {
        enum Kind { LOGO, SEARCH, HOME, TX, INVOICE, EXCEL, REPORT, SETTINGS, MOON, AVATAR, USER, BUILDING, CALENDAR, HASH, COIN, LAYERS, TRASH, PRINT, SEND, BARCODE }
        private final Kind k; private final Color col; private final int sz;
        FlatIcon(Kind k, Color col, int sz) { this.k = k; this.col = col; this.sz = sz; }
        @Override public int getIconWidth() { return sz; }
        @Override public int getIconHeight() { return sz; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(col); g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            int s = sz;
            switch (k) {
                case LOGO: g2.fillRoundRect(x + 1, y + 1, s - 2, s - 2, 6, 6); g2.setColor(Color.WHITE); g2.drawRect(x + 6, y + 6, s - 12, s - 12); break;
                case AVATAR: g2.fillOval(x, y, s, s); g2.setColor(Color.WHITE); g2.fillOval(x + s / 3, y + s / 5, s / 3, s / 3); g2.drawArc(x + s / 4, y + s / 2 + 2, s / 2, s / 3, 0, 180); break;
                case SEARCH: g2.drawOval(x + 2, y + 2, s - 6, s - 6); g2.drawLine(x + s - 5, y + s - 5, x + s - 2, y + s - 2); break;
                case HOME: g2.drawPolygon(new int[]{x + 2, x + s / 2, x + s - 2}, new int[]{y + s / 2, y + 2, y + s / 2}, 3); g2.drawRect(x + 4, y + s / 2, s - 8, s / 2 - 2); break;
                case TX: g2.drawLine(x + 4, y + 3, x + 4, y + s - 3); g2.drawLine(x + s - 4, y + 3, x + s - 4, y + s - 3); break;
                case INVOICE: case REPORT: g2.drawRoundRect(x + 2, y + 1, s - 4, s - 2, 3, 3); g2.drawLine(x + 5, y + 5, x + s - 5, y + 5); g2.drawLine(x + 5, y + 9, x + s - 5, y + 9); break;
                case EXCEL: case LAYERS: g2.drawRect(x + 2, y + 2, s - 4, s - 4); g2.drawLine(x + 2, y + s / 2, x + s - 2, y + s / 2); g2.drawLine(x + s / 2, y + 2, x + s / 2, y + s - 2); break;
                case SETTINGS: g2.drawOval(x + 4, y + 4, s - 8, s - 8); g2.drawOval(x + 2, y + 2, s - 4, s - 4); break;
                case MOON: g2.drawArc(x + 2, y + 2, s - 4, s - 4, 40, 260); break;
                case USER: g2.drawOval(x + s / 3, y + 2, s / 3, s / 3); g2.drawArc(x + 2, y + s / 2 + 1, s - 4, s / 2, 0, 180); break;
                case BUILDING: g2.drawRect(x + 3, y + 2, s - 6, s - 4); break;
                case CALENDAR: g2.drawRect(x + 2, y + 3, s - 4, s - 5); g2.drawLine(x + 2, y + 7, x + s - 2, y + 7); break;
                case HASH: g2.drawLine(x + 5, y + 2, x + 4, y + s - 2); g2.drawLine(x + s - 4, y + 2, x + s - 5, y + s - 2); g2.drawLine(x + 2, y + 5, x + s - 2, y + 5); g2.drawLine(x + 2, y + s - 5, x + s - 2, y + s - 5); break;
                case COIN: g2.drawOval(x + 2, y + 2, s - 4, s - 4); g2.drawLine(x + s / 2, y + 4, x + s / 2, y + s - 4); break;
                case TRASH: g2.drawLine(x + 2, y + 4, x + s - 2, y + 4); g2.drawRect(x + 4, y + 4, s - 8, s - 6); break;
                case PRINT: g2.drawRect(x + 3, y + 1, s - 6, 4); g2.drawRect(x + 2, y + 5, s - 4, s - 7); break;
                case SEND: g2.drawPolygon(new int[]{x + 2, x + s - 2, x + 6}, new int[]{y + 2, y + s / 2, y + s - 2}, 3); break;
                case BARCODE:
                    g2.drawLine(x + 2, y + 2, x + 2, y + s - 2);
                    g2.drawLine(x + 5, y + 2, x + 5, y + s - 2);
                    g2.drawLine(x + 9, y + 2, x + 9, y + s - 2);
                    g2.drawLine(x + 12, y + 2, x + 12, y + s - 2);
                    break;
            }
            g2.dispose();
        }
    }
}
