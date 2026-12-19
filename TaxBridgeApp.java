import javax.swing.*;
import javax.swing.border.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.print.*;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

public class TaxBridgeApp {

    // --- DYNAMIC THEME PALETTE (Light matches screenshot, Dark Mode toggle supported) ---
    static boolean darkMode = false;
    static Color BG_SIDEBAR, BG_MAIN, BG_PREVIEW_WELL, BG_CARD, BG_SEGMENT, BG_INPUT;
    static Color BORDER_LINE, TEXT_MAIN, TEXT_MUTED, TEXT_FAINT;
    static final Color BLUE_PRIMARY  = new Color(37, 99, 235);  // #2563EB (Screenshot Blue)
    static final Color BLUE_HOVER    = new Color(29, 78, 216);
    static final Color TEAL_BADGE    = new Color(6, 78, 59);    // #064E3B (Screenshot emblem)
    static final Color PILL_GREEN_BG = new Color(220, 252, 231);
    static final Color PILL_GREEN_FG = new Color(22, 101, 52);
    static final Color PILL_AMBER_BG = new Color(254, 243, 199);
    static final Color PILL_AMBER_FG = new Color(146, 64, 14);

    static void applyPalette() {
        if (!darkMode) {
            BG_SIDEBAR      = new Color(249, 250, 251);
            BG_MAIN         = Color.WHITE;
            BG_PREVIEW_WELL = new Color(243, 244, 246);
            BG_CARD         = Color.WHITE;
            BG_SEGMENT      = new Color(243, 244, 246);
            BG_INPUT        = Color.WHITE;
            BORDER_LINE     = new Color(229, 231, 235);
            TEXT_MAIN       = new Color(17, 24, 39);
            TEXT_MUTED      = new Color(107, 114, 128);
            TEXT_FAINT      = new Color(156, 163, 175);
        } else {
            BG_SIDEBAR      = new Color(17, 24, 39);
            BG_MAIN         = new Color(15, 23, 42);
            BG_PREVIEW_WELL = new Color(10, 15, 28);
            BG_CARD         = new Color(30, 41, 59);
            BG_SEGMENT      = new Color(30, 41, 59);
            BG_INPUT        = new Color(15, 23, 42);
            BORDER_LINE     = new Color(51, 65, 85);
            TEXT_MAIN       = new Color(248, 250, 252);
            TEXT_MUTED      = new Color(148, 163, 184);
            TEXT_FAINT      = new Color(100, 116, 139);
        }
    }

    // --- SELLER PROFILE ---
    private static String sellerName   = "Malawi Traders Ltd";
    private static String sellerEmail  = "billing@malawitraders.mw";
    private static String sellerAddr   = "Area 3, Lilongwe · TIN 30001234";
    private static String sellerTin    = "30001234";
    private static String eisEndpoint  = "https://dev-eis-portal.mra.mw/api/v1/invoices";

    // --- DOMAIN MODELS ---
    enum TaxCategory {
        STANDARD_17_5("17.5%", "Standard VAT (17.5%)", 0.175),
        ZERO_RATED("0%", "Zero-Rated (0%)", 0.0),
        EXEMPT("Exempt", "VAT Exempt", 0.0);

        final String shortLabel, fullLabel;
        final double rate;
        TaxCategory(String shortLabel, String fullLabel, double rate) {
            this.shortLabel = shortLabel; this.fullLabel = fullLabel; this.rate = rate;
        }
        @Override public String toString() { return shortLabel; }
    }

    enum SyncStatus { DRAFT, VALIDATED, QUEUED_OFFLINE }

    static class LineItem {
        String name;
        int qty;
        double unitPrice;
        TaxCategory tax;

        LineItem(String name, int qty, double unitPrice, TaxCategory tax) {
            this.name = name; this.qty = qty; this.unitPrice = unitPrice; this.tax = tax;
        }
        double lineSubtotal() { return qty * unitPrice; }
        double lineVat()      { return lineSubtotal() * tax.rate; }
        double lineTotal()    { return lineSubtotal() + lineVat(); }
    }

    static class Invoice {
        String localId;
        String issueDate;
        String dueDate;
        String buyerName;
        String buyerTin;
        String buyerAddress;
        List<LineItem> items = new ArrayList<>();
        double discountAmount;
        double subtotal;
        double vatAmount;
        double grandTotal;
        SyncStatus status = SyncStatus.DRAFT;
        String fiscalRef = "DRAFT-PREVIEW";
        String qrPayload = "https://eis-portal.mra.mw/verify?draft=true";

        void recalculate() {
            subtotal = 0; vatAmount = 0;
            for (LineItem it : items) {
                subtotal += it.lineSubtotal();
                vatAmount += it.lineVat();
            }
            grandTotal = Math.max(0, (subtotal + vatAmount) - discountAmount);
        }

        String itemsSummary() {
            if (items.isEmpty()) return "-";
            if (items.size() == 1) return items.get(0).name;
            return items.get(0).name + " (+" + (items.size() - 1) + " more)";
        }

        String toJsonPayload() {
            StringBuilder sb = new StringBuilder();
            sb.append("{\n");
            sb.append("  \"seller\": { \"name\": \"").append(esc(sellerName)).append("\", \"tin\": \"").append(esc(sellerTin)).append("\" },\n");
            sb.append("  \"invoiceNo\": \"").append(esc(localId)).append("\",\n");
            sb.append("  \"issueDate\": \"").append(esc(issueDate)).append("\",\n");
            sb.append("  \"buyer\": { \"name\": \"").append(esc(buyerName)).append("\", \"tin\": \"").append(esc(buyerTin.isEmpty() ? "B2C" : buyerTin)).append("\" },\n");
            sb.append("  \"items\": [\n");
            for (int i = 0; i < items.size(); i++) {
                LineItem it = items.get(i);
                sb.append("    { \"name\": \"").append(esc(it.name)).append("\", \"qty\": ").append(it.qty)
                  .append(", \"unitPriceMWK\": ").append(String.format("%.2f", it.unitPrice))
                  .append(", \"tax\": \"").append(it.tax.name()).append("\" }")
                  .append(i < items.size() - 1 ? "," : "").append("\n");
            }
            sb.append("  ],\n");
            sb.append("  \"totals\": { \"subtotal\": ").append(String.format("%.2f", subtotal))
              .append(", \"discount\": ").append(String.format("%.2f", discountAmount))
              .append(", \"vat\": ").append(String.format("%.2f", vatAmount))
              .append(", \"grandTotalMWK\": ").append(String.format("%.2f", grandTotal)).append(" }\n");
            sb.append("}");
            return sb.toString();
        }
    }

    // --- TAX API CLIENT ---
    static class EISTaxClient {
        boolean offlineSimulated = false;
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        private static final boolean USE_LIVE = false;

        void submit(Invoice inv) throws IOException {
            if (offlineSimulated) throw new IOException("Offline mode active");
            if (USE_LIVE) {
                try {
                    HttpRequest req = HttpRequest.newBuilder().uri(URI.create(eisEndpoint))
                            .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(inv.toJsonPayload())).build();
                    HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
                    if (r.statusCode() < 200 || r.statusCode() >= 300) throw new IOException("HTTP " + r.statusCode());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted");
                }
            }
            String code = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            inv.status = SyncStatus.VALIDATED;
            inv.fiscalRef = "MW-EIS-" + LocalDate.now().format(DateTimeFormatter.ofPattern("yyMMdd")) + "-" + code;
            inv.qrPayload = "https://eis-portal.mra.mw/verify?ref=" + inv.fiscalRef + "&tin=" + sellerTin + "&amt=" + String.format("%.2f", inv.grandTotal);
        }
    }

    // --- APP STATE ---
    private static final Path STORE_FILE = Paths.get("eis_ledger.db");
    private static final List<Invoice> ledger = new ArrayList<>();
    private static final EISTaxClient taxClient = new EISTaxClient();
    private static String activePage = "INVOICE"; // DASHBOARD, TRANSACTIONS, INVOICE, EXCEL, REPORTS, SETTINGS

    // Draft invoice state (persists across theme toggle)
    private static final List<ItemRowControl> draftItemRows = new ArrayList<>();
    private static Invoice activePreviewInvoice;
    private static boolean showPreviewPane = true;
    private static boolean previewJsonMode = false;

    // UI References
    private static JFrame frame;
    private static CardLayout pageCards;
    private static JPanel pageHolder;
    private static JPanel itemsContainer;
    private static FloatingField fBuyerName, fBuyerTin, fIssueDate, fDueDate, fInvNumber, fDiscount;
    private static JCheckBox discountCheck;
    private static InvoicePaperCanvas paperCanvas;
    private static JTextArea jsonPreviewArea;
    private static DefaultTableModel ledgerModel;
    private static TableRowSorter<DefaultTableModel> ledgerSorter;
    private static JTable ledgerTable;
    private static JLabel dashSalesLbl, dashVatLbl, dashValidLbl, dashQueueLbl, sidebarQueueBadge;
    private static SidebarButton navDash, navTx, navInv, navExcel, navRep, navSet;

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); } catch (Exception ignored) {}
            loadLedgerFromDisk();
            if (draftItemRows.isEmpty()) {
                draftItemRows.add(new ItemRowControl("Portland Cement 50kg", "4", "22500", TaxCategory.STANDARD_17_5));
                draftItemRows.add(new ItemRowControl("Steel Roofing Sheets", "6", "14000", TaxCategory.STANDARD_17_5));
            }
            applyPalette();
            frame = new JFrame("TaxBridge EIS — Fiscal Invoicing Suite");
            frame.setSize(1340, 820);
            frame.setMinimumSize(new Dimension(1100, 700));
            frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            frame.setLocationRelativeTo(null);
            rebuildFullWindow();
            frame.setVisible(true);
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

        pageHolder.add(createInvoiceWorkspace(), "INVOICE");
        pageHolder.add(createDashboardPage(), "DASHBOARD");
        pageHolder.add(createTransactionsPage(), "TRANSACTIONS");
        pageHolder.add(createExcelBridgePage(), "EXCEL");
        pageHolder.add(createReportsPage(), "REPORTS");
        pageHolder.add(createSettingsPage(), "SETTINGS");

        root.add(pageHolder, BorderLayout.CENTER);
        frame.setContentPane(root);
        switchPage(activePage);
        refreshAllDataViews();
        syncDraftToPreview();
        frame.revalidate();
        frame.repaint();
    }

    // --- TOP MENU BAR (Native File / Invoices / Excel / Compliance) ---
    private static JMenuBar createTopMenuBar() {
        JMenuBar bar = new JMenuBar();
        bar.setBackground(BG_CARD);
        bar.setBorder(new MatteBorder(0, 0, 1, 0, BORDER_LINE));
        int mask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();

        JMenu file = new JMenu("File");
        JMenuItem mPrint = new JMenuItem("Print Invoice / Receipt...");
        mPrint.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_P, mask));
        mPrint.addActionListener(e -> printInvoice(activePreviewInvoice));

        JMenuItem mExport = new JMenuItem("Export Ledger to Excel CSV...");
        mExport.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_E, mask));
        mExport.addActionListener(e -> exportLedgerCsv());

        JMenuItem mExit = new JMenuItem("Exit");
        mExit.addActionListener(e -> System.exit(0));
        file.add(mPrint); file.add(mExport); file.addSeparator(); file.add(mExit);

        JMenu inv = new JMenu("Invoices");
        JMenuItem mIssue = new JMenuItem("Issue & Fiscalize Current Invoice");
        mIssue.addActionListener(e -> issueCurrentDraft());
        JMenuItem mCopy = new JMenuItem("Copy EIS JSON Payload");
        mCopy.addActionListener(e -> copyPreviewJson());
        inv.add(mIssue); inv.add(mCopy);

        JMenu excel = new JMenu("Excel");
        JMenuItem mImp = new JMenuItem("Import Sales CSV...");
        mImp.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_I, mask));
        mImp.addActionListener(e -> importCsvBatch());
        JMenuItem mSamp = new JMenuItem("Generate Sample Excel CSV");
        mSamp.addActionListener(e -> createSampleCsv());
        excel.add(mImp); excel.add(mSamp);

        JMenu comp = new JMenu("Compliance");
        JMenuItem mSync = new JMenuItem("Sync Offline Queue");
        mSync.addActionListener(e -> syncOfflineQueue());
        JMenuItem mNet = new JMenuItem("Toggle Online / Offline Simulation");
        mNet.addActionListener(e -> { taxClient.offlineSimulated = !taxClient.offlineSimulated; rebuildFullWindow(); });
        comp.add(mSync); comp.add(mNet);

        bar.add(file); bar.add(inv); bar.add(excel); bar.add(comp);
        return bar;
    }

    // --- LEFT SIDEBAR (Matches creatinf screenshot) ---
    private static JPanel createSidebar() {
        JPanel side = new JPanel(new BorderLayout());
        side.setPreferredSize(new Dimension(220, 0));
        side.setBackground(BG_SIDEBAR);
        side.setBorder(new CompoundBorder(
                new MatteBorder(0, 0, 0, 1, BORDER_LINE),
                new EmptyBorder(16, 14, 14, 14)
        ));

        // Top: Brand + Quick Search
        JPanel top = new JPanel();
        top.setOpaque(false);
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));

        JPanel brandRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        brandRow.setOpaque(false);
        brandRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        brandRow.add(new JLabel(new FlatIcon(FlatIcon.Kind.LOGO, BLUE_PRIMARY, 22)));
        JLabel brandName = new JLabel("taxbridge");
        brandName.setFont(new Font("SansSerif", Font.BOLD, 17));
        brandName.setForeground(TEXT_MAIN);
        brandRow.add(brandName);

        ModernSearchBox searchBox = new ModernSearchBox("Search", "Ctrl F");
        searchBox.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        searchBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        searchBox.field.getDocument().addDocumentListener(new DocumentListener() {
            void filter() {
                String q = searchBox.field.getText().trim();
                if (!q.isEmpty() && !"TRANSACTIONS".equals(activePage)) switchPage("TRANSACTIONS");
                if (ledgerSorter != null) {
                    ledgerSorter.setRowFilter(q.isEmpty() ? null : RowFilter.regexFilter("(?i)" + Pattern.quote(q)));
                }
            }
            @Override public void insertUpdate(DocumentEvent e) { filter(); }
            @Override public void removeUpdate(DocumentEvent e) { filter(); }
            @Override public void changedUpdate(DocumentEvent e) { filter(); }
        });

        JLabel menuHeader = new JLabel("MENU");
        menuHeader.setFont(new Font("SansSerif", Font.BOLD, 10));
        menuHeader.setForeground(TEXT_FAINT);
        menuHeader.setBorder(new EmptyBorder(14, 6, 6, 0));
        menuHeader.setAlignmentX(Component.LEFT_ALIGNMENT);

        navDash  = new SidebarButton("Dashboard", FlatIcon.Kind.HOME, () -> switchPage("DASHBOARD"));
        navTx    = new SidebarButton("Transactions", FlatIcon.Kind.TX, () -> switchPage("TRANSACTIONS"));
        navInv   = new SidebarButton("Invoice", FlatIcon.Kind.INVOICE, () -> switchPage("INVOICE"));
        navExcel = new SidebarButton("Excel Bridge", FlatIcon.Kind.EXCEL, () -> switchPage("EXCEL"));
        navRep   = new SidebarButton("VAT Reports", FlatIcon.Kind.REPORT, () -> switchPage("REPORTS"));

        top.add(brandRow);
        top.add(Box.createVerticalStrut(14));
        top.add(searchBox);
        top.add(menuHeader);
        top.add(navDash);   top.add(Box.createVerticalStrut(2));
        top.add(navTx);     top.add(Box.createVerticalStrut(2));
        top.add(navInv);    top.add(Box.createVerticalStrut(2));
        top.add(navExcel);  top.add(Box.createVerticalStrut(2));
        top.add(navRep);

        // Bottom: EIS Status, Settings, Dark Mode Toggle, Business Profile Card
        JPanel bottom = new JPanel();
        bottom.setOpaque(false);
        bottom.setLayout(new BoxLayout(bottom, BoxLayout.Y_AXIS));

        // Offline/Online status pill button
        JPanel netCard = new JPanel(new BorderLayout(6, 0));
        netCard.setOpaque(true);
        netCard.setBackground(taxClient.offlineSimulated ? PILL_AMBER_BG : PILL_GREEN_BG);
        netCard.setBorder(new EmptyBorder(7, 10, 7, 10));
        netCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        netCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        netCard.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        JLabel netLbl = new JLabel(taxClient.offlineSimulated ? "● Offline Queue" : "● MRA EIS Online");
        netLbl.setFont(new Font("SansSerif", Font.BOLD, 11));
        netLbl.setForeground(taxClient.offlineSimulated ? PILL_AMBER_FG : PILL_GREEN_FG);
        sidebarQueueBadge = new JLabel("0");
        sidebarQueueBadge.setFont(new Font("SansSerif", Font.BOLD, 11));
        sidebarQueueBadge.setForeground(taxClient.offlineSimulated ? PILL_AMBER_FG : PILL_GREEN_FG);
        netCard.add(netLbl, BorderLayout.WEST);
        netCard.add(sidebarQueueBadge, BorderLayout.EAST);
        netCard.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                taxClient.offlineSimulated = !taxClient.offlineSimulated;
                rebuildFullWindow();
            }
        });

        navSet = new SidebarButton("Settings", FlatIcon.Kind.SETTINGS, () -> switchPage("SETTINGS"));

        // Dark mode toggle row
        JPanel darkRow = new JPanel(new BorderLayout());
        darkRow.setOpaque(false);
        darkRow.setBorder(new EmptyBorder(6, 8, 6, 4));
        darkRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        darkRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel darkLbl = new JLabel("Dark Mode", new FlatIcon(FlatIcon.Kind.MOON, TEXT_MUTED, 14), SwingConstants.LEFT);
        darkLbl.setIconTextGap(9);
        darkLbl.setFont(new Font("SansSerif", Font.PLAIN, 12));
        darkLbl.setForeground(TEXT_MUTED);
        ToggleSwitch darkSwitch = new ToggleSwitch(darkMode);
        darkSwitch.addActionListener(e -> {
            darkMode = darkSwitch.isSelected();
            rebuildFullWindow();
        });
        darkRow.add(darkLbl, BorderLayout.WEST);
        darkRow.add(darkSwitch, BorderLayout.EAST);

        // User Profile Card at bottom
        RoundedBox profileCard = new RoundedBox(10, BG_CARD, BORDER_LINE);
        profileCard.setLayout(new BorderLayout(8, 0));
        profileCard.setBorder(new EmptyBorder(8, 10, 8, 10));
        profileCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 50));
        profileCard.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel avatar = new JLabel(new FlatIcon(FlatIcon.Kind.AVATAR, BLUE_PRIMARY, 28));
        JPanel pText = new JPanel(new GridLayout(2, 1));
        pText.setOpaque(false);
        JLabel pName = new JLabel(truncate(sellerName, 17));
        pName.setFont(new Font("SansSerif", Font.BOLD, 11));
        pName.setForeground(TEXT_MAIN);
        JLabel pEmail = new JLabel("TIN: " + sellerTin);
        pEmail.setFont(new Font("SansSerif", Font.PLAIN, 10));
        pEmail.setForeground(TEXT_MUTED);
        pText.add(pName); pText.add(pEmail);
        profileCard.add(avatar, BorderLayout.WEST);
        profileCard.add(pText, BorderLayout.CENTER);

        bottom.add(netCard);
        bottom.add(Box.createVerticalStrut(6));
        bottom.add(navSet);
        bottom.add(darkRow);
        bottom.add(Box.createVerticalStrut(8));
        bottom.add(profileCard);

        side.add(top, BorderLayout.NORTH);
        side.add(bottom, BorderLayout.SOUTH);
        return side;
    }

    // --- PRIMARY SCREEN: CREATE INVOICE + LIVE PREVIEW (Exact Reference Layout) ---
    private static JPanel createInvoiceWorkspace() {
        JPanel split = new JPanel(new GridLayout(1, showPreviewPane ? 2 : 1, 0, 0));
        split.setOpaque(false);

        // LEFT HALF: Create Invoice Form
        JPanel formOuter = new JPanel(new BorderLayout());
        formOuter.setBackground(BG_MAIN);
        formOuter.setBorder(new EmptyBorder(18, 24, 18, 24));

        // Top Breadcrumb + Title + Show Preview Toggle + Segmented Switch
        JPanel formHeader = new JPanel();
        formHeader.setOpaque(false);
        formHeader.setLayout(new BoxLayout(formHeader, BoxLayout.Y_AXIS));

        JLabel breadcrumb = new JLabel("Invoice  >  Create Invoice");
        breadcrumb.setFont(new Font("SansSerif", Font.PLAIN, 11));
        breadcrumb.setForeground(TEXT_MUTED);
        breadcrumb.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel titleRow = new JPanel(new BorderLayout());
        titleRow.setOpaque(false);
        titleRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        titleRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));

        JPanel titleLeft = new JPanel(new GridLayout(2, 1, 0, 2));
        titleLeft.setOpaque(false);
        JLabel h1 = new JLabel("Create Invoice");
        h1.setFont(new Font("SansSerif", Font.BOLD, 19));
        h1.setForeground(TEXT_MAIN);
        JLabel sub = new JLabel("Create a fiscal invoice and validate it with MRA EIS.");
        sub.setFont(new Font("SansSerif", Font.PLAIN, 12));
        sub.setForeground(TEXT_MUTED);
        titleLeft.add(h1); titleLeft.add(sub);

        JPanel previewToggleWrap = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        previewToggleWrap.setOpaque(false);
        JLabel prevLbl = new JLabel("Show Preview");
        prevLbl.setFont(new Font("SansSerif", Font.BOLD, 12));
        prevLbl.setForeground(TEXT_MAIN);
        ToggleSwitch prevSwitch = new ToggleSwitch(showPreviewPane);
        prevSwitch.addActionListener(e -> {
            showPreviewPane = prevSwitch.isSelected();
            rebuildFullWindow();
        });
        previewToggleWrap.add(prevLbl);
        previewToggleWrap.add(prevSwitch);

        titleRow.add(titleLeft, BorderLayout.WEST);
        titleRow.add(previewToggleWrap, BorderLayout.EAST);

        // Segmented Tabs: Standard | Offline Mode | Batch CSV
        SegmentedPillBar modeTabs = new SegmentedPillBar(
                new String[]{"Standard", "Offline Queue", "Batch CSV"},
                taxClient.offlineSimulated ? 1 : 0,
                idx -> {
                    if (idx == 0) { taxClient.offlineSimulated = false; rebuildFullWindow(); }
                    else if (idx == 1) { taxClient.offlineSimulated = true; rebuildFullWindow(); }
                    else switchPage("EXCEL");
                });
        modeTabs.setAlignmentX(Component.LEFT_ALIGNMENT);
        modeTabs.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));

        formHeader.add(breadcrumb);
        formHeader.add(Box.createVerticalStrut(10));
        formHeader.add(titleRow);
        formHeader.add(Box.createVerticalStrut(12));
        formHeader.add(modeTabs);
        formHeader.add(Box.createVerticalStrut(14));

        // Scrollable Form Fields Body
        JPanel formBody = new JPanel();
        formBody.setOpaque(false);
        formBody.setLayout(new BoxLayout(formBody, BoxLayout.Y_AXIS));

        JLabel sec1 = new JLabel("Invoice Information");
        sec1.setFont(new Font("SansSerif", Font.BOLD, 13));
        sec1.setForeground(TEXT_MAIN);
        sec1.setAlignmentX(Component.LEFT_ALIGNMENT);
        formBody.add(sec1);
        formBody.add(Box.createVerticalStrut(10));

        // Initialize or preserve inputs
        if (fBuyerName == null) fBuyerName = new FloatingField("Buyer Name*", "Blantyre Distributors Ltd", FlatIcon.Kind.USER);
        if (fBuyerTin == null)  fBuyerTin  = new FloatingField("Billed To (Buyer TIN)", "30048192 (or B2C)", FlatIcon.Kind.BUILDING);
        if (fIssueDate == null) fIssueDate = new FloatingField("Date Issue*", LocalDate.now().toString(), FlatIcon.Kind.CALENDAR);
        if (fDueDate == null)   fDueDate   = new FloatingField("Due Date*", LocalDate.now().plusDays(14).toString(), FlatIcon.Kind.CALENDAR);
        if (fInvNumber == null) {
            fInvNumber = new FloatingField("Invoice Number", "", FlatIcon.Kind.HASH);
            fInvNumber.setText("#INV-" + (ledger.size() + 1001));
        }

        JPanel row1 = new JPanel(new GridLayout(1, 2, 10, 0));
        row1.setOpaque(false);
        row1.setMaximumSize(new Dimension(Integer.MAX_VALUE, 48));
        row1.setAlignmentX(Component.LEFT_ALIGNMENT);
        row1.add(fBuyerName); row1.add(fBuyerTin);

        JPanel row2 = new JPanel(new GridLayout(1, 2, 10, 0));
        row2.setOpaque(false);
        row2.setMaximumSize(new Dimension(Integer.MAX_VALUE, 48));
        row2.setAlignmentX(Component.LEFT_ALIGNMENT);
        row2.add(fIssueDate); row2.add(fDueDate);

        fInvNumber.setMaximumSize(new Dimension(Integer.MAX_VALUE, 48));
        fInvNumber.setAlignmentX(Component.LEFT_ALIGNMENT);

        formBody.add(row1); formBody.add(Box.createVerticalStrut(10));
        formBody.add(row2); formBody.add(Box.createVerticalStrut(10));
        formBody.add(fInvNumber); formBody.add(Box.createVerticalStrut(18));

        // Invoice Items / Service Section
        JLabel sec2 = new JLabel("Invoice Items/Service");
        sec2.setFont(new Font("SansSerif", Font.BOLD, 13));
        sec2.setForeground(TEXT_MAIN);
        sec2.setAlignmentX(Component.LEFT_ALIGNMENT);
        formBody.add(sec2);
        formBody.add(Box.createVerticalStrut(8));

        FloatingField currencyField = new FloatingField("Currency*", "", FlatIcon.Kind.COIN);
        currencyField.setText("MWK — Malawian Kwacha");
        currencyField.setEditable(false);
        currencyField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 48));
        currencyField.setAlignmentX(Component.LEFT_ALIGNMENT);
        formBody.add(currencyField);
        formBody.add(Box.createVerticalStrut(10));

        itemsContainer = new JPanel();
        itemsContainer.setOpaque(false);
        itemsContainer.setLayout(new BoxLayout(itemsContainer, BoxLayout.Y_AXIS));
        itemsContainer.setAlignmentX(Component.LEFT_ALIGNMENT);
        rebuildItemCards();
        formBody.add(itemsContainer);

        // + Add Items button
        PillButton addItemBtn = new PillButton("+ Add Items", BG_CARD, TEXT_MAIN, BG_SEGMENT, BORDER_LINE);
        addItemBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        addItemBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        addItemBtn.addActionListener(e -> {
            draftItemRows.add(new ItemRowControl("", "1", "0", TaxCategory.STANDARD_17_5));
            rebuildItemCards();
            syncDraftToPreview();
        });
        formBody.add(Box.createVerticalStrut(6));
        formBody.add(addItemBtn);
        formBody.add(Box.createVerticalStrut(14));

        // Discount Row
        JPanel discRow = new JPanel(new BorderLayout(10, 0));
        discRow.setOpaque(false);
        discRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));
        discRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        if (discountCheck == null) {
            discountCheck = new JCheckBox("Add Discount (MWK)");
            discountCheck.setOpaque(false);
            discountCheck.setFont(new Font("SansSerif", Font.BOLD, 12));
            discountCheck.addActionListener(e -> syncDraftToPreview());
        }
        discountCheck.setForeground(TEXT_MAIN);
        if (fDiscount == null) fDiscount = new FloatingField("Discount MWK", "0.00", FlatIcon.Kind.COIN);
        fDiscount.setPreferredSize(new Dimension(160, 44));
        discRow.add(discountCheck, BorderLayout.WEST);
        discRow.add(fDiscount, BorderLayout.EAST);
        formBody.add(discRow);

        // Hook live preview listeners to header fields
        attachLiveSync(fBuyerName, fBuyerTin, fIssueDate, fDueDate, fInvNumber, fDiscount);

        JScrollPane formScroll = new JScrollPane(formBody);
        formScroll.setBorder(null);
        formScroll.setOpaque(false);
        formScroll.getViewport().setOpaque(false);
        formScroll.getVerticalScrollBar().setUnitIncrement(14);

        formOuter.add(formHeader, BorderLayout.NORTH);
        formOuter.add(formScroll, BorderLayout.CENTER);
        split.add(formOuter);

        // RIGHT HALF: Top Bar + Floating Paper Invoice Preview
        if (showPreviewPane) {
            split.add(createRightPreviewPane());
        }

        return split;
    }

    private static JPanel createRightPreviewPane() {
        JPanel right = new JPanel(new BorderLayout());
        right.setBackground(BG_PREVIEW_WELL);
        right.setBorder(new MatteBorder(0, 1, 0, 0, BORDER_LINE));

        // TOP ACTION BAR (Preview | Receipt/JSON | Print | Issue & Fiscalize)
        JPanel topBar = new JPanel(new BorderLayout(10, 0));
        topBar.setBackground(BG_PREVIEW_WELL);
        topBar.setBorder(new EmptyBorder(16, 20, 10, 20));

        JPanel leftActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        leftActions.setOpaque(false);
        JLabel prevTitle = new JLabel("Preview");
        prevTitle.setFont(new Font("SansSerif", Font.BOLD, 16));
        prevTitle.setForeground(TEXT_MAIN);

        SegmentedPillBar viewSwitch = new SegmentedPillBar(
                new String[]{"Receipt", "EIS JSON"},
                previewJsonMode ? 1 : 0,
                idx -> {
                    previewJsonMode = (idx == 1);
                    rebuildFullWindow();
                });
        viewSwitch.setPreferredSize(new Dimension(150, 32));
        leftActions.add(prevTitle);
        leftActions.add(viewSwitch);

        JPanel rightActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        rightActions.setOpaque(false);
        PillButton printBtn = new PillButton("Print", BG_CARD, TEXT_MAIN, BG_SEGMENT, BORDER_LINE);
        printBtn.setIcon(new FlatIcon(FlatIcon.Kind.PRINT, TEXT_MUTED, 13));
        printBtn.addActionListener(e -> printInvoice(activePreviewInvoice));

        PillButton sendBtn = new PillButton("Issue & Fiscalize", BLUE_PRIMARY, Color.WHITE, BLUE_HOVER, null);
        sendBtn.setIcon(new FlatIcon(FlatIcon.Kind.SEND, Color.WHITE, 13));
        sendBtn.addActionListener(e -> issueCurrentDraft());

        rightActions.add(printBtn);
        rightActions.add(sendBtn);

        topBar.add(leftActions, BorderLayout.WEST);
        topBar.add(rightActions, BorderLayout.EAST);

        right.add(topBar, BorderLayout.NORTH);

        if (!previewJsonMode) {
            paperCanvas = new InvoicePaperCanvas();
            JScrollPane scroll = new JScrollPane(paperCanvas);
            scroll.setBorder(null);
            scroll.getViewport().setBackground(BG_PREVIEW_WELL);
            scroll.getVerticalScrollBar().setUnitIncrement(14);
            right.add(scroll, BorderLayout.CENTER);
        } else {
            jsonPreviewArea = new JTextArea();
            jsonPreviewArea.setEditable(false);
            jsonPreviewArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
            jsonPreviewArea.setBackground(BG_CARD);
            jsonPreviewArea.setForeground(TEXT_MAIN);
            jsonPreviewArea.setBorder(new EmptyBorder(16, 16, 16, 16));
            JPanel pad = new JPanel(new BorderLayout());
            pad.setOpaque(false);
            pad.setBorder(new EmptyBorder(8, 20, 20, 20));
            JScrollPane jScroll = new JScrollPane(jsonPreviewArea);
            jScroll.setBorder(new LineBorder(BORDER_LINE, 1));
            pad.add(jScroll, BorderLayout.CENTER);
            right.add(pad, BorderLayout.CENTER);
        }
        return right;
    }

    private static void rebuildItemCards() {
        if (itemsContainer == null) return;
        itemsContainer.removeAll();
        for (int idx = 0; idx < draftItemRows.size(); idx++) {
            ItemRowControl row = draftItemRows.get(idx);
            RoundedBox card = new RoundedBox(10, BG_CARD, BORDER_LINE);
            card.setLayout(new BorderLayout(0, 8));
            card.setBorder(new EmptyBorder(10, 12, 12, 12));
            card.setMaximumSize(new Dimension(Integer.MAX_VALUE, 140));
            card.setAlignmentX(Component.LEFT_ALIGNMENT);

            JPanel hdr = new JPanel(new BorderLayout());
            hdr.setOpaque(false);
            JLabel itemTitle = new JLabel("Item " + (idx + 1));
            itemTitle.setFont(new Font("SansSerif", Font.BOLD, 12));
            itemTitle.setForeground(TEXT_MAIN);
            hdr.add(itemTitle, BorderLayout.WEST);

            if (draftItemRows.size() > 1) {
                JButton delBtn = new JButton(new FlatIcon(FlatIcon.Kind.TRASH, TEXT_MUTED, 14));
                delBtn.setBorderPainted(false); delBtn.setContentAreaFilled(false); delBtn.setFocusPainted(false);
                delBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                final int removeIdx = idx;
                delBtn.addActionListener(e -> {
                    draftItemRows.remove(removeIdx);
                    rebuildItemCards();
                    syncDraftToPreview();
                });
                hdr.add(delBtn, BorderLayout.EAST);
            }

            row.nameField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
            JPanel subGrid = new JPanel(new GridLayout(1, 3, 8, 0));
            subGrid.setOpaque(false);
            subGrid.add(row.qtyField);
            subGrid.add(row.taxBox);
            subGrid.add(row.priceField);

            JPanel inner = new JPanel();
            inner.setOpaque(false);
            inner.setLayout(new BoxLayout(inner, BoxLayout.Y_AXIS));
            inner.add(row.nameField);
            inner.add(Box.createVerticalStrut(8));
            inner.add(subGrid);

            card.add(hdr, BorderLayout.NORTH);
            card.add(inner, BorderLayout.CENTER);
            itemsContainer.add(card);
            itemsContainer.add(Box.createVerticalStrut(8));
        }
        itemsContainer.revalidate();
        itemsContainer.repaint();
    }

    // --- OTHER SIDEBAR PAGES (Dashboard, Transactions, Excel Bridge, Reports, Settings) ---
    private static JPanel createDashboardPage() {
        JPanel p = new JPanel(new BorderLayout(0, 16));
        p.setBackground(BG_MAIN);
        p.setBorder(new EmptyBorder(24, 28, 24, 28));

        JLabel title = new JLabel("Compliance Dashboard");
        title.setFont(new Font("SansSerif", Font.BOLD, 20));
        title.setForeground(TEXT_MAIN);

        JPanel kpis = new JPanel(new GridLayout(1, 4, 14, 0));
        kpis.setOpaque(false);
        kpis.setPreferredSize(new Dimension(0, 110));

        dashSalesLbl = new JLabel("MWK 0.00");
        dashVatLbl   = new JLabel("MWK 0.00");
        dashValidLbl = new JLabel("0");
        dashQueueLbl = new JLabel("0");

        kpis.add(makeKpiBox("GROSS REVENUE", dashSalesLbl, TEXT_MAIN));
        kpis.add(makeKpiBox("17.5% VAT COLLECTED", dashVatLbl, BLUE_PRIMARY));
        kpis.add(makeKpiBox("MRA EIS VALIDATED", dashValidLbl, PILL_GREEN_FG));
        kpis.add(makeKpiBox("PENDING OFFLINE SYNC", dashQueueLbl, PILL_AMBER_FG));

        JPanel top = new JPanel(new BorderLayout(0, 14));
        top.setOpaque(false);
        top.add(title, BorderLayout.NORTH);
        top.add(kpis, BorderLayout.CENTER);

        RoundedBox quick = new RoundedBox(12, BG_CARD, BORDER_LINE);
        quick.setLayout(new FlowLayout(FlowLayout.LEFT, 12, 16));
        quick.setBorder(new EmptyBorder(10, 16, 10, 16));
        PillButton goInv = new PillButton("+ Create New Invoice", BLUE_PRIMARY, Color.WHITE, BLUE_HOVER, null);
        goInv.addActionListener(e -> switchPage("INVOICE"));
        PillButton goSync = new PillButton("Sync Offline Queue", BG_CARD, TEXT_MAIN, BG_SEGMENT, BORDER_LINE);
        goSync.addActionListener(e -> syncOfflineQueue());
        quick.add(goInv);
        quick.add(goSync);

        p.add(top, BorderLayout.NORTH);
        p.add(quick, BorderLayout.CENTER);
        return p;
    }

    private static JPanel makeKpiBox(String label, JLabel val, Color accent) {
        RoundedBox box = new RoundedBox(12, BG_CARD, BORDER_LINE);
        box.setLayout(new BorderLayout(0, 6));
        box.setBorder(new EmptyBorder(14, 16, 14, 16));
        JLabel l = new JLabel(label);
        l.setFont(new Font("SansSerif", Font.BOLD, 10));
        l.setForeground(TEXT_MUTED);
        val.setFont(new Font("SansSerif", Font.BOLD, 19));
        val.setForeground(accent);
        box.add(l, BorderLayout.NORTH);
        box.add(val, BorderLayout.CENTER);
        return box;
    }

    private static JPanel createTransactionsPage() {
        JPanel p = new JPanel(new BorderLayout(0, 14));
        p.setBackground(BG_MAIN);
        p.setBorder(new EmptyBorder(24, 28, 24, 28));

        JPanel hdr = new JPanel(new BorderLayout());
        hdr.setOpaque(false);
        JLabel title = new JLabel("Fiscal Transactions Ledger");
        title.setFont(new Font("SansSerif", Font.BOLD, 20));
        title.setForeground(TEXT_MAIN);

        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        btns.setOpaque(false);
        PillButton syncBtn = new PillButton("Sync Offline Queue", BLUE_PRIMARY, Color.WHITE, BLUE_HOVER, null);
        syncBtn.addActionListener(e -> syncOfflineQueue());
        PillButton expBtn = new PillButton("Export Excel CSV", BG_CARD, TEXT_MAIN, BG_SEGMENT, BORDER_LINE);
        expBtn.addActionListener(e -> exportLedgerCsv());
        PillButton prtBtn = new PillButton("Print Selected", BG_CARD, TEXT_MAIN, BG_SEGMENT, BORDER_LINE);
        prtBtn.addActionListener(e -> {
            int vr = ledgerTable.getSelectedRow();
            if (vr >= 0) printInvoice(ledger.get(ledgerTable.convertRowIndexToModel(vr)));
            else JOptionPane.showMessageDialog(frame, "Select a row first.");
        });
        btns.add(prtBtn); btns.add(expBtn); btns.add(syncBtn);
        hdr.add(title, BorderLayout.WEST); hdr.add(btns, BorderLayout.EAST);

        String[] cols = {"Invoice", "Date", "Buyer", "TIN", "Items", "VAT (MWK)", "Total (MWK)", "Status", "Fiscal Ref"};
        ledgerModel = new DefaultTableModel(cols, 0) {
            @Override public boolean isCellEditable(int r, int c) { return false; }
        };
        ledgerTable = new JTable(ledgerModel);
        ledgerSorter = new TableRowSorter<>(ledgerModel);
        ledgerTable.setRowSorter(ledgerSorter);
        ledgerTable.setRowHeight(40);
        ledgerTable.setShowVerticalLines(false);
        ledgerTable.setGridColor(BORDER_LINE);
        ledgerTable.setBackground(BG_CARD);
        ledgerTable.setForeground(TEXT_MAIN);
        ledgerTable.setSelectionBackground(new Color(239, 246, 255));
        ledgerTable.setSelectionForeground(TEXT_MAIN);
        ledgerTable.getTableHeader().setPreferredSize(new Dimension(0, 36));
        ledgerTable.getColumnModel().getColumn(7).setCellRenderer(new StatusPillRenderer());

        // Double click row -> load into Invoice Preview!
        ledgerTable.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && ledgerTable.getSelectedRow() >= 0) {
                    activePreviewInvoice = ledger.get(ledgerTable.convertRowIndexToModel(ledgerTable.getSelectedRow()));
                    switchPage("INVOICE");
                    if (paperCanvas != null) paperCanvas.setInvoice(activePreviewInvoice);
                }
            }
        });

        JScrollPane sc = new JScrollPane(ledgerTable);
        sc.setBorder(new LineBorder(BORDER_LINE, 1));
        sc.getViewport().setBackground(BG_CARD);

        p.add(hdr, BorderLayout.NORTH);
        p.add(sc, BorderLayout.CENTER);
        return p;
    }

    private static JPanel createExcelBridgePage() {
        JPanel p = new JPanel(new BorderLayout(0, 14));
        p.setBackground(BG_MAIN);
        p.setBorder(new EmptyBorder(24, 28, 24, 28));

        JLabel title = new JLabel("Excel CSV Bridge");
        title.setFont(new Font("SansSerif", Font.BOLD, 20));
        title.setForeground(TEXT_MAIN);

        RoundedBox card = new RoundedBox(12, BG_CARD, BORDER_LINE);
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBorder(new EmptyBorder(24, 24, 24, 24));

        JLabel desc = new JLabel("<html>Import daily sales exported from Microsoft Excel (.csv) and batch-validate them with MRA EIS.</html>");
        desc.setFont(new Font("SansSerif", Font.PLAIN, 13));
        desc.setForeground(TEXT_MUTED);
        desc.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        PillButton samp = new PillButton("1. Create Sample Excel CSV", BG_CARD, TEXT_MAIN, BG_SEGMENT, BORDER_LINE);
        samp.addActionListener(e -> createSampleCsv());
        PillButton imp = new PillButton("2. Import & Fiscalize CSV", BLUE_PRIMARY, Color.WHITE, BLUE_HOVER, null);
        imp.addActionListener(e -> importCsvBatch());
        PillButton exp = new PillButton("3. Export Full Ledger CSV", BG_CARD, TEXT_MAIN, BG_SEGMENT, BORDER_LINE);
        exp.addActionListener(e -> exportLedgerCsv());
        row.add(samp); row.add(imp); row.add(exp);

        card.add(desc);
        card.add(Box.createVerticalStrut(18));
        card.add(row);

        p.add(title, BorderLayout.NORTH);
        p.add(card, BorderLayout.NORTH);
        JPanel wrap = new JPanel(new BorderLayout(0, 14));
        wrap.setBackground(BG_MAIN);
        wrap.setBorder(new EmptyBorder(24, 28, 24, 28));
        wrap.add(title, BorderLayout.NORTH);
        wrap.add(card, BorderLayout.CENTER);
        return wrap;
    }

    private static JPanel createReportsPage() {
        JPanel p = new JPanel(new BorderLayout(0, 14));
        p.setBackground(BG_MAIN);
        p.setBorder(new EmptyBorder(24, 28, 24, 28));

        JLabel title = new JLabel("MRA Monthly VAT Return Summary");
        title.setFont(new Font("SansSerif", Font.BOLD, 20));
        title.setForeground(TEXT_MAIN);

        double std = 0, vat = 0, zero = 0, ex = 0; int q = 0;
        for (Invoice i : ledger) {
            if (i.status == SyncStatus.QUEUED_OFFLINE) q++;
            for (LineItem it : i.items) {
                if (it.tax == TaxCategory.STANDARD_17_5) { std += it.lineSubtotal(); vat += it.lineVat(); }
                else if (it.tax == TaxCategory.ZERO_RATED) zero += it.lineSubtotal();
                else ex += it.lineSubtotal();
            }
        }
        JTextArea report = new JTextArea(String.format(
                "TAXPAYER : %s (TIN: %s)\n" +
                "----------------------------------------------------\n" +
                "Standard-Rated Supplies (Excl. VAT) : MWK %,.2f\n" +
                "Output VAT Payable (17.5%%)          : MWK %,.2f\n" +
                "Zero-Rated Supplies (0%%)            : MWK %,.2f\n" +
                "Exempt Supplies                     : MWK %,.2f\n" +
                "----------------------------------------------------\n" +
                "Total Invoices : %d   |   Pending Offline Sync : %d",
                sellerName, sellerTin, std, vat, zero, ex, ledger.size(), q));
        report.setEditable(false);
        report.setFont(new Font("Monospaced", Font.PLAIN, 13));
        report.setBackground(BG_CARD);
        report.setForeground(TEXT_MAIN);
        report.setBorder(new EmptyBorder(18, 18, 18, 18));

        p.add(title, BorderLayout.NORTH);
        p.add(new JScrollPane(report), BorderLayout.CENTER);
        return p;
    }

    private static JPanel createSettingsPage() {
        JPanel p = new JPanel(new BorderLayout(0, 14));
        p.setBackground(BG_MAIN);
        p.setBorder(new EmptyBorder(24, 28, 24, 28));

        JLabel title = new JLabel("Taxpayer & MRA EIS Settings");
        title.setFont(new Font("SansSerif", Font.BOLD, 20));
        title.setForeground(TEXT_MAIN);

        RoundedBox card = new RoundedBox(12, BG_CARD, BORDER_LINE);
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBorder(new EmptyBorder(20, 20, 20, 20));

        FloatingField sName  = new FloatingField("Business Name", sellerName, FlatIcon.Kind.BUILDING); sName.setText(sellerName);
        FloatingField sTin   = new FloatingField("Seller TIN", sellerTin, FlatIcon.Kind.HASH); sTin.setText(sellerTin);
        FloatingField sEmail = new FloatingField("Billing Email", sellerEmail, FlatIcon.Kind.USER); sEmail.setText(sellerEmail);
        FloatingField sAddr  = new FloatingField("Business Address", sellerAddr, FlatIcon.Kind.BUILDING); sAddr.setText(sellerAddr);
        FloatingField sUrl   = new FloatingField("MRA EIS Endpoint", eisEndpoint, FlatIcon.Kind.SETTINGS); sUrl.setText(eisEndpoint);

        for (FloatingField f : new FloatingField[]{sName, sTin, sEmail, sAddr, sUrl}) {
            f.setMaximumSize(new Dimension(520, 48));
            f.setAlignmentX(Component.LEFT_ALIGNMENT);
            card.add(f); card.add(Box.createVerticalStrut(10));
        }

        PillButton save = new PillButton("Save Profile", BLUE_PRIMARY, Color.WHITE, BLUE_HOVER, null);
        save.setAlignmentX(Component.LEFT_ALIGNMENT);
        save.addActionListener(e -> {
            sellerName = sName.getText().trim();
            sellerTin = sTin.getText().trim();
            sellerEmail = sEmail.getText().trim();
            sellerAddr = sAddr.getText().trim();
            eisEndpoint = sUrl.getText().trim();
            rebuildFullWindow();
            JOptionPane.showMessageDialog(frame, "Saved taxpayer settings!");
        });
        card.add(save);

        p.add(title, BorderLayout.NORTH);
        p.add(card, BorderLayout.CENTER);
        return p;
    }

    // --- NAVIGATION & DATA SYNC ---
    private static void switchPage(String name) {
        activePage = name;
        pageCards.show(pageHolder, name);
        navDash.setActive("DASHBOARD".equals(name));
        navTx.setActive("TRANSACTIONS".equals(name));
        navInv.setActive("INVOICE".equals(name));
        navExcel.setActive("EXCEL".equals(name));
        navRep.setActive("REPORTS".equals(name));
        navSet.setActive("SETTINGS".equals(name));
    }

    private static void syncDraftToPreview() {
        Invoice draft = new Invoice();
        draft.localId = fInvNumber != null && !fInvNumber.getText().trim().isEmpty() ? fInvNumber.getText().trim() : "#INV-" + (ledger.size() + 1001);
        draft.issueDate = fIssueDate != null ? fIssueDate.getText().trim() : LocalDate.now().toString();
        draft.dueDate = fDueDate != null ? fDueDate.getText().trim() : LocalDate.now().plusDays(14).toString();
        draft.buyerName = fBuyerName != null && !fBuyerName.getText().trim().isEmpty() ? fBuyerName.getText().trim() : "Customer Name";
        draft.buyerTin = fBuyerTin != null ? fBuyerTin.getText().trim() : "";
        draft.buyerAddress = draft.buyerTin.isEmpty() ? "Walk-in B2C Sale" : "TIN: " + draft.buyerTin;

        for (ItemRowControl r : draftItemRows) {
            String nm = r.nameField.getText().trim();
            int q = parseIntSafe(r.qtyField.getText().trim(), 1);
            double pr = parseDoubleSafe(r.priceField.getText().trim(), 0.0);
            TaxCategory tx = (TaxCategory) r.taxBox.getSelectedItem();
            draft.items.add(new LineItem(nm.isEmpty() ? "Item" : nm, q, pr, tx));
        }

        if (discountCheck != null && discountCheck.isSelected() && fDiscount != null) {
            draft.discountAmount = parseDoubleSafe(fDiscount.getText().trim(), 0.0);
        }
        draft.recalculate();
        activePreviewInvoice = draft;

        if (paperCanvas != null) paperCanvas.setInvoice(draft);
        if (jsonPreviewArea != null) jsonPreviewArea.setText(draft.toJsonPayload());
    }

    private static void issueCurrentDraft() {
        syncDraftToPreview();
        if (fBuyerName.getText().trim().isEmpty()) {
            JOptionPane.showMessageDialog(frame, "Please enter a Buyer Name before issuing.");
            return;
        }
        Invoice inv = activePreviewInvoice;
        try {
            taxClient.submit(inv);
        } catch (IOException offline) {
            inv.status = SyncStatus.QUEUED_OFFLINE;
            inv.fiscalRef = "PENDING-SYNC";
            inv.qrPayload = "OFFLINE-QUEUE:" + inv.localId;
        }
        ledger.add(0, inv);
        saveLedgerToDisk();
        refreshAllDataViews();
        if (paperCanvas != null) paperCanvas.setInvoice(inv);
        if (jsonPreviewArea != null) jsonPreviewArea.setText(inv.toJsonPayload());

        JOptionPane.showMessageDialog(frame,
                "Invoice " + inv.localId + " processed!\nStatus: " + inv.status + "\nFiscal Ref: " + inv.fiscalRef,
                "EIS Result", JOptionPane.INFORMATION_MESSAGE);

        // Prepare next invoice number
        fInvNumber.setText("#INV-" + (ledger.size() + 1001));
    }

    private static void syncOfflineQueue() {
        if (taxClient.offlineSimulated) {
            JOptionPane.showMessageDialog(frame, "Click the 'Offline Queue' pill in the sidebar to switch back Online first.");
            return;
        }
        int synced = 0;
        for (Invoice inv : ledger) {
            if (inv.status == SyncStatus.QUEUED_OFFLINE) {
                try { taxClient.submit(inv); synced++; } catch (IOException ignored) { break; }
            }
        }
        saveLedgerToDisk();
        refreshAllDataViews();
        JOptionPane.showMessageDialog(frame, "Synced " + synced + " offline invoice(s) to MRA EIS!");
    }

    private static void refreshAllDataViews() {
        double sales = 0, vat = 0; int valid = 0, queued = 0;
        if (ledgerModel != null) ledgerModel.setRowCount(0);
        for (Invoice i : ledger) {
            sales += i.grandTotal; vat += i.vatAmount;
            if (i.status == SyncStatus.VALIDATED) valid++;
            if (i.status == SyncStatus.QUEUED_OFFLINE) queued++;
            if (ledgerModel != null) {
                ledgerModel.addRow(new Object[]{
                        i.localId, i.issueDate, i.buyerName, i.buyerTin.isEmpty() ? "B2C" : i.buyerTin,
                        i.itemsSummary(), String.format("%,.2f", i.vatAmount), String.format("%,.2f", i.grandTotal),
                        i.status, i.fiscalRef
                });
            }
        }
        if (dashSalesLbl != null) dashSalesLbl.setText(String.format("MWK %,.2f", sales));
        if (dashVatLbl != null)   dashVatLbl.setText(String.format("MWK %,.2f", vat));
        if (dashValidLbl != null) dashValidLbl.setText(String.valueOf(valid));
        if (dashQueueLbl != null) dashQueueLbl.setText(String.valueOf(queued));
        if (sidebarQueueBadge != null) sidebarQueueBadge.setText(queued > 0 ? queued + " queued" : "OK");
    }

    private static void printInvoice(Invoice inv) {
        if (inv == null) return;
        PrinterJob job = PrinterJob.getPrinterJob();
        job.setJobName("TaxBridge Invoice " + inv.localId);
        job.setPrintable((g, pf, page) -> {
            if (page > 0) return Printable.NO_SUCH_PAGE;
            Graphics2D g2 = (Graphics2D) g;
            g2.translate(pf.getImageableX() + 24, pf.getImageableY() + 24);
            InvoicePaperCanvas.drawSheetContent(g2, inv, 430);
            return Printable.PAGE_EXISTS;
        });
        if (job.printDialog()) {
            try { job.print(); } catch (PrinterException ex) { JOptionPane.showMessageDialog(frame, ex.getMessage()); }
        }
    }

    private static void copyPreviewJson() {
        if (activePreviewInvoice == null) return;
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(activePreviewInvoice.toJsonPayload()), null);
        JOptionPane.showMessageDialog(frame, "Copied EIS JSON to clipboard.");
    }

    private static void createSampleCsv() {
        Path sample = Paths.get("sample_excel_sales.csv");
        String csv = "BuyerName,BuyerTIN,ItemDescription,Qty,UnitPriceMWK,TaxType\n" +
                     "Lilongwe Hardware Ltd,30048192,Cement 50kg Bags,40,22500,STANDARD_17_5\n" +
                     "Kamuzu Pharmacy,30119402,Paracetamol 100s,15,4500,EXEMPT\n";
        try {
            Files.writeString(sample, csv, StandardCharsets.UTF_8);
            JOptionPane.showMessageDialog(frame, "Created " + sample.toAbsolutePath());
        } catch (IOException ex) { JOptionPane.showMessageDialog(frame, ex.getMessage()); }
    }

    private static void importCsvBatch() {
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
                inv.localId = "#INV-" + (ledger.size() + 1001);
                inv.issueDate = LocalDate.now().toString();
                inv.dueDate = LocalDate.now().plusDays(14).toString();
                inv.buyerName = p[0].trim(); inv.buyerTin = p[1].trim();
                inv.items.add(new LineItem(p[2].trim(), Integer.parseInt(p[3].trim()), Double.parseDouble(p[4].trim()), TaxCategory.valueOf(p[5].trim())));
                inv.recalculate();
                try { taxClient.submit(inv); } catch (IOException ex) { inv.status = SyncStatus.QUEUED_OFFLINE; inv.fiscalRef = "PENDING-SYNC"; }
                ledger.add(0, inv);
                n++;
            }
            saveLedgerToDisk();
            refreshAllDataViews();
            JOptionPane.showMessageDialog(frame, "Imported " + n + " invoice(s)!");
        } catch (Exception ex) { JOptionPane.showMessageDialog(frame, "Import error: " + ex.getMessage()); }
    }

    private static void exportLedgerCsv() {
        JFileChooser jc = new JFileChooser(new File("."));
        jc.setSelectedFile(new File("taxbridge_export.csv"));
        if (jc.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) return;
        List<String> lines = new ArrayList<>();
        lines.add("Invoice,Date,Buyer,TIN,Items,Subtotal,VAT,GrandTotal,Status,FiscalRef");
        for (Invoice i : ledger) {
            lines.add(String.join(",", "\"" + i.localId + "\"", i.issueDate, "\"" + i.buyerName + "\"", i.buyerTin,
                    "\"" + i.itemsSummary() + "\"", String.format("%.2f", i.subtotal), String.format("%.2f", i.vatAmount),
                    String.format("%.2f", i.grandTotal), i.status.name(), i.fiscalRef));
        }
        try { Files.write(jc.getSelectedFile().toPath(), lines, StandardCharsets.UTF_8); } catch (IOException ignored) {}
    }

    private static void saveLedgerToDisk() {
        List<String> lines = new ArrayList<>();
        for (Invoice i : ledger) {
            StringBuilder itStr = new StringBuilder();
            for (int k = 0; k < i.items.size(); k++) {
                LineItem it = i.items.get(k);
                if (k > 0) itStr.append(";");
                itStr.append(it.name.replace("~", "-").replace(";", ",")).append("~").append(it.qty)
                     .append("~").append(it.unitPrice).append("~").append(it.tax.name());
            }
            lines.add(String.join("|", i.localId, i.issueDate, i.dueDate, i.buyerName.replace("|", "-"),
                    i.buyerTin, itStr.toString(), String.valueOf(i.discountAmount),
                    i.status.name(), i.fiscalRef, i.qrPayload));
        }
        try { Files.write(STORE_FILE, lines, StandardCharsets.UTF_8); } catch (IOException ignored) {}
    }

    private static void loadLedgerFromDisk() {
        if (!Files.exists(STORE_FILE)) return;
        try {
            for (String line : Files.readAllLines(STORE_FILE, StandardCharsets.UTF_8)) {
                String[] p = line.split("\\|", -1);
                if (p.length < 10) continue;
                Invoice i = new Invoice();
                i.localId = p[0]; i.issueDate = p[1]; i.dueDate = p[2]; i.buyerName = p[3]; i.buyerTin = p[4];
                for (String seg : p[5].split(";")) {
                    String[] f = seg.split("~");
                    if (f.length == 4) i.items.add(new LineItem(f[0], Integer.parseInt(f[1]), Double.parseDouble(f[2]), TaxCategory.valueOf(f[3])));
                }
                i.discountAmount = Double.parseDouble(p[6]);
                i.status = SyncStatus.valueOf(p[7]); i.fiscalRef = p[8]; i.qrPayload = p[9];
                i.recalculate();
                ledger.add(i);
            }
        } catch (Exception ignored) {}
    }

    // --- HELPERS ---
    private static void attachLiveSync(FloatingField... fields) {
        DocumentListener dl = new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { syncDraftToPreview(); }
            @Override public void removeUpdate(DocumentEvent e) { syncDraftToPreview(); }
            @Override public void changedUpdate(DocumentEvent e) { syncDraftToPreview(); }
        };
        for (FloatingField f : fields) f.getDocument().addDocumentListener(dl);
    }

    static class ItemRowControl {
        FloatingField nameField, qtyField, priceField;
        JComboBox<TaxCategory> taxBox;
        ItemRowControl(String n, String q, String p, TaxCategory t) {
            nameField = new FloatingField("Item Name", "Product or service", FlatIcon.Kind.PUZZLE); nameField.setText(n);
            qtyField = new FloatingField("QTY", "1", FlatIcon.Kind.LAYERS); qtyField.setText(q);
            priceField = new FloatingField("Unit Price", "0.00", FlatIcon.Kind.COIN); priceField.setText(p);
            taxBox = new JComboBox<>(TaxCategory.values()); taxBox.setSelectedItem(t);
            taxBox.setBackground(Color.WHITE);
            attachLiveSync(nameField, qtyField, priceField);
            taxBox.addActionListener(e -> syncDraftToPreview());
        }
    }

    private static int parseIntSafe(String s, int def) { try { return Math.max(1, Integer.parseInt(s)); } catch (Exception e) { return def; } }
    private static double parseDoubleSafe(String s, double def) { try { return Double.parseDouble(s); } catch (Exception e) { return def; } }
    private static String esc(String s) { return s.replace("\\", "\\\\").replace("\"", "\\\""); }
    private static String truncate(String s, int m) { return s.length() <= m ? s : s.substring(0, m - 2) + ".."; }

    // =========================================================================
    // CUSTOM COMPONENTS MATCHING SCREENSHOT
    // =========================================================================

    static class FloatingField extends JTextField {
        private final String label, placeholder;
        private final FlatIcon.Kind iconKind;
        FloatingField(String label, String placeholder, FlatIcon.Kind iconKind) {
            this.label = label; this.placeholder = placeholder; this.iconKind = iconKind;
            setOpaque(false);
            setFont(new Font("SansSerif", Font.PLAIN, 12));
            setForeground(TEXT_MAIN);
            setCaretColor(TEXT_MAIN);
            setBorder(new AbstractBorder() {
                @Override public Insets getBorderInsets(Component c) { return new Insets(15, 32, 7, 10); }
                @Override public void paintBorder(Component c, Graphics g, int x, int y, int w, int h) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    boolean foc = c.hasFocus();
                    g2.setColor(foc ? BLUE_PRIMARY : BORDER_LINE);
                    g2.setStroke(new BasicStroke(foc ? 1.5f : 1f));
                    g2.draw(new RoundRectangle2D.Double(x + 0.5, y + 6, w - 1.5, h - 7, 8, 8));

                    // Cut-out white/bg notch behind floating label
                    g2.setFont(new Font("SansSerif", Font.BOLD, 10));
                    FontMetrics fm = g2.getFontMetrics();
                    int lw = fm.stringWidth(label) + 8;
                    g2.setColor(BG_INPUT);
                    g2.fillRect(x + 10, y, lw, 12);

                    g2.setColor(foc ? BLUE_PRIMARY : TEXT_MUTED);
                    g2.drawString(label, x + 14, y + 10);
                    g2.dispose();
                }
            });
            addFocusListener(new FocusAdapter() {
                @Override public void focusGained(FocusEvent e) { repaint(); }
                @Override public void focusLost(FocusEvent e) { repaint(); }
            });
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(BG_INPUT);
            g2.fill(new RoundRectangle2D.Double(1, 6, getWidth() - 2, getHeight() - 7, 8, 8));
            super.paintComponent(g);

            // Left icon
            new FlatIcon(iconKind, hasFocus() ? BLUE_PRIMARY : TEXT_MUTED, 14).paintIcon(this, g2, 11, (getHeight() + 6) / 2 - 7);
            if (getText().isEmpty() && !hasFocus()) {
                g2.setColor(TEXT_FAINT);
                g2.setFont(getFont());
                g2.drawString(placeholder, 32, (getHeight() + 6) / 2 + 4);
            }
            g2.dispose();
        }
    }

    static class ModernSearchBox extends JPanel {
        JTextField field = new JTextField();
        ModernSearchBox(String ph, String hint) {
            setOpaque(false);
            setLayout(new BorderLayout(6, 0));
            setBorder(new EmptyBorder(4, 10, 4, 8));
            field.setOpaque(false);
            field.setBorder(null);
            field.setForeground(TEXT_MAIN);
            field.setFont(new Font("SansSerif", Font.PLAIN, 12));
            JLabel icon = new JLabel(new FlatIcon(FlatIcon.Kind.SEARCH, TEXT_MUTED, 13));
            JLabel kbd = new JLabel(hint);
            kbd.setFont(new Font("SansSerif", Font.BOLD, 10));
            kbd.setForeground(TEXT_MUTED);
            add(icon, BorderLayout.WEST); add(field, BorderLayout.CENTER); add(kbd, BorderLayout.EAST);
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(BG_CARD);
            g2.fill(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8));
            g2.setColor(BORDER_LINE);
            g2.draw(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8));
            g2.dispose();
            super.paintComponent(g);
        }
    }

    static class SegmentedPillBar extends JPanel {
        SegmentedPillBar(String[] labels, int activeIdx, java.util.function.IntConsumer onSelect) {
            setOpaque(false);
            setLayout(new GridLayout(1, labels.length, 4, 0));
            setBorder(new EmptyBorder(3, 3, 3, 3));
            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                boolean act = (i == activeIdx);
                PillButton b = new PillButton(labels[i], act ? BG_CARD : new Color(0, 0, 0, 0),
                        act ? TEXT_MAIN : TEXT_MUTED, act ? BG_CARD : new Color(0, 0, 0, 12), act ? BORDER_LINE : null);
                b.setFont(new Font("SansSerif", act ? Font.BOLD : Font.PLAIN, 12));
                b.addActionListener(e -> onSelect.accept(idx));
                add(b);
            }
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(BG_SEGMENT);
            g2.fill(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8));
            g2.dispose();
            super.paintComponent(g);
        }
    }

    static class SidebarButton extends JButton {
        private boolean active = false, hovered = false;
        private final FlatIcon.Kind kind;
        SidebarButton(String text, FlatIcon.Kind kind, Runnable action) {
            super(text);
            this.kind = kind;
            setHorizontalAlignment(SwingConstants.LEFT);
            setIconTextGap(10);
            setContentAreaFilled(false); setFocusPainted(false); setBorderPainted(false); setOpaque(false);
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setBorder(new EmptyBorder(7, 10, 7, 10));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addActionListener(e -> action.run());
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hovered = false; repaint(); }
            });
        }
        void setActive(boolean a) { this.active = a; repaint(); }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            if (active || hovered) {
                g2.setColor(active ? BG_CARD : BG_SEGMENT);
                g2.fill(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8));
                if (active) {
                    g2.setColor(BORDER_LINE);
                    g2.draw(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8));
                }
            }
            g2.dispose();
            setForeground(active ? TEXT_MAIN : TEXT_MUTED);
            setFont(new Font("SansSerif", active ? Font.BOLD : Font.PLAIN, 13));
            setIcon(new FlatIcon(kind, active ? TEXT_MAIN : TEXT_MUTED, 15));
            super.paintComponent(g);
        }
    }

    static class ToggleSwitch extends JToggleButton {
        ToggleSwitch(boolean on) {
            super("", on);
            setPreferredSize(new Dimension(38, 22));
            setContentAreaFilled(false); setFocusPainted(false); setBorderPainted(false); setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(isSelected() ? BLUE_PRIMARY : BORDER_LINE);
            g2.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), 22, 22));
            g2.setColor(Color.WHITE);
            int kx = isSelected() ? getWidth() - 19 : 3;
            g2.fillOval(kx, 3, 16, 16);
            g2.dispose();
        }
    }

    static class PillButton extends JButton {
        private final Color bg, fg, hover, borderCol;
        private boolean hovered = false;
        PillButton(String text, Color bg, Color fg, Color hover, Color borderCol) {
            super(text);
            this.bg = bg; this.fg = fg; this.hover = hover; this.borderCol = borderCol;
            setContentAreaFilled(false); setFocusPainted(false); setBorderPainted(false); setOpaque(false);
            setFont(new Font("SansSerif", Font.BOLD, 12));
            setForeground(fg);
            setBorder(new EmptyBorder(7, 13, 7, 13));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hovered = false; repaint(); }
            });
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(hovered ? hover : bg);
            g2.fill(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8));
            if (borderCol != null) {
                g2.setColor(borderCol);
                g2.draw(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8));
            }
            g2.dispose();
            setForeground(fg);
            super.paintComponent(g);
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
            g2.dispose();
            super.paintComponent(g);
        }
    }

    static class StatusPillRenderer extends JComponent implements TableCellRenderer {
        private SyncStatus status; private boolean sel;
        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
            status = (v instanceof SyncStatus) ? (SyncStatus) v : SyncStatus.DRAFT; sel = s; return this;
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(sel ? new Color(239, 246, 255) : BG_CARD);
            g2.fillRect(0, 0, getWidth(), getHeight());
            boolean ok = status == SyncStatus.VALIDATED;
            String lbl = ok ? "● Validated" : "● Queued";
            g2.setFont(new Font("SansSerif", Font.BOLD, 11));
            int pw = g2.getFontMetrics().stringWidth(lbl) + 16, ph = 22, py = (getHeight() - ph) / 2;
            g2.setColor(ok ? PILL_GREEN_BG : PILL_AMBER_BG);
            g2.fill(new RoundRectangle2D.Double(6, py, pw, ph, 12, 12));
            g2.setColor(ok ? PILL_GREEN_FG : PILL_AMBER_FG);
            g2.drawString(lbl, 14, py + 15);
            g2.dispose();
        }
    }

    // --- FLOATING PAPER INVOICE SHEET (Matches Right Side of Reference) ---
    static class InvoicePaperCanvas extends JPanel {
        private Invoice inv;
        InvoicePaperCanvas() { setBackground(BG_PREVIEW_WELL); setPreferredSize(new Dimension(480, 680)); }
        void setInvoice(Invoice inv) { this.inv = inv; repaint(); }

        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (inv == null) return;
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            int sheetW = Math.min(460, getWidth() - 40);
            int sheetH = 610;
            int sx = (getWidth() - sheetW) / 2;
            int sy = 16;

            // Stacked background paper effect (like screenshot)
            g2.setColor(new Color(229, 231, 235));
            g2.fill(new RoundRectangle2D.Double(sx + 10, sy - 6, sheetW - 20, sheetH, 10, 10));

            // Main White Sheet
            g2.setColor(Color.WHITE);
            g2.fill(new RoundRectangle2D.Double(sx, sy, sheetW, sheetH, 10, 10));
            g2.setColor(new Color(229, 231, 235));
            g2.draw(new RoundRectangle2D.Double(sx, sy, sheetW, sheetH, 10, 10));

            g2.translate(sx + 26, sy + 28);
            drawSheetContent(g2, inv, sheetW - 52);
            g2.dispose();
        }

        static void drawSheetContent(Graphics2D g2, Invoice inv, int w) {
            Color dark = new Color(17, 24, 39), muted = new Color(107, 114, 128), line = new Color(229, 231, 235);
            int y = 0;

            // Header: INVOICE + Round Emblem
            g2.setColor(dark); g2.setFont(new Font("SansSerif", Font.BOLD, 20));
            g2.drawString("INVOICE", 0, y + 18);
            g2.setColor(muted); g2.setFont(new Font("SansSerif", Font.PLAIN, 11));
            g2.drawString("Invoice Number  " + inv.localId, 0, y + 36);

            // Round Teal Brand Emblem (Top Right)
            g2.setColor(TEAL_BADGE);
            g2.fillOval(w - 40, y, 40, 40);
            g2.setColor(new Color(167, 243, 208));
            g2.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            int cx = w - 20, cy = y + 20;
            g2.drawLine(cx - 8, cy, cx + 8, cy);
            g2.drawLine(cx, cy - 8, cx, cy + 8);
            g2.drawLine(cx - 6, cy - 6, cx + 6, cy + 6);
            g2.drawLine(cx - 6, cy + 6, cx + 6, cy - 6);
            g2.setStroke(new BasicStroke(1f));

            y += 62;

            // 2-Column Billed by / Billed to
            int col2 = w / 2 + 10;
            g2.setColor(muted); g2.setFont(new Font("SansSerif", Font.PLAIN, 10));
            g2.drawString("Billed by:", 0, y);
            g2.drawString("Billed to:", col2, y);
            y += 15;
            g2.setColor(dark); g2.setFont(new Font("SansSerif", Font.BOLD, 12));
            g2.drawString(truncate(sellerName, 24), 0, y);
            g2.drawString(truncate(inv.buyerName, 24), col2, y);
            y += 14;
            g2.setColor(muted); g2.setFont(new Font("SansSerif", Font.PLAIN, 10));
            g2.drawString(sellerEmail, 0, y);
            g2.drawString(inv.buyerAddress, col2, y);
            y += 14;
            g2.drawString(sellerAddr, 0, y);

            y += 26;
            g2.drawString("Date Issue:", 0, y);
            g2.drawString("EIS Status:", col2, y);
            y += 15;
            g2.setColor(dark); g2.setFont(new Font("SansSerif", Font.BOLD, 11));
            g2.drawString(inv.issueDate, 0, y);
            g2.setColor(inv.status == SyncStatus.VALIDATED ? PILL_GREEN_FG : PILL_AMBER_FG);
            g2.drawString(inv.status == SyncStatus.VALIDATED ? "MRA EIS VALIDATED" : inv.status.name(), col2, y);

            y += 28;
            g2.setColor(dark); g2.setFont(new Font("SansSerif", Font.BOLD, 11));
            g2.drawString("Invoice Items/Service", 0, y);
            y += 12;

            // Table Header
            g2.setColor(new Color(249, 250, 251));
            g2.fillRect(0, y, w, 24);
            g2.setColor(muted); g2.setFont(new Font("SansSerif", Font.BOLD, 10));
            g2.drawString("Item Name", 8, y + 16);
            g2.drawString("QTY", (int)(w * 0.50), y + 16);
            g2.drawString("Tax", (int)(w * 0.65), y + 16);
            drawRight(g2, "Amount (MWK)", w - 8, y + 16);
            y += 24;

            // Table Rows (max 5 visible cleanly)
            int shown = Math.min(inv.items.size(), 5);
            for (int i = 0; i < shown; i++) {
                LineItem it = inv.items.get(i);
                g2.setColor(dark); g2.setFont(new Font("SansSerif", Font.PLAIN, 11));
                g2.drawString(truncate(it.name, 24), 8, y + 18);
                g2.drawString(String.valueOf(it.qty), (int)(w * 0.50), y + 18);
                g2.drawString(it.tax.shortLabel, (int)(w * 0.65), y + 18);
                drawRight(g2, String.format("%,.2f", it.lineSubtotal()), w - 8, y + 18);
                y += 26;
                g2.setColor(line); g2.drawLine(0, y, w, y);
            }

            y += 18;
            int totX = (int)(w * 0.48);
            g2.setColor(muted); g2.setFont(new Font("SansSerif", Font.PLAIN, 11));
            g2.drawString("Subtotal", totX, y);
            drawRight(g2, String.format("MWK %,.2f", inv.subtotal), w - 6, y); y += 18;

            if (inv.discountAmount > 0) {
                g2.drawString("Discount", totX, y);
                drawRight(g2, String.format("- MWK %,.2f", inv.discountAmount), w - 6, y); y += 18;
            }

            g2.drawString("VAT (17.5%)", totX, y);
            drawRight(g2, String.format("MWK %,.2f", inv.vatAmount), w - 6, y); y += 22;

            g2.setColor(dark); g2.setFont(new Font("SansSerif", Font.BOLD, 13));
            g2.drawString("Grand Total", totX, y);
            drawRight(g2, String.format("MWK %,.2f", inv.grandTotal), w - 6, y);

            y += 22;
            // Note / Fiscal Ref Pill Box
            g2.setColor(new Color(249, 250, 251));
            g2.fill(new RoundRectangle2D.Double(0, y, w, 26, 6, 6));
            g2.setColor(line);
            g2.draw(new RoundRectangle2D.Double(0, y, w, 26, 6, 6));
            g2.setColor(muted); g2.setFont(new Font("Monospaced", Font.BOLD, 10));
            g2.drawString("Fiscal Ref: " + inv.fiscalRef, 10, y + 17);

            y += 40;
            // Bottom: QR Code + Verification Info
            drawQrCode(g2, inv.qrPayload, 0, y, 76);
            g2.setColor(dark); g2.setFont(new Font("SansSerif", Font.BOLD, 11));
            g2.drawString("MRA EIS Verification", 90, y + 16);
            g2.setColor(muted); g2.setFont(new Font("SansSerif", Font.PLAIN, 10));
            g2.drawString("Scan QR to verify VAT invoice", 90, y + 32);
            g2.drawString("Seller TIN: " + sellerTin, 90, y + 48);
        }

        private static void drawRight(Graphics2D g2, String s, int rx, int y) {
            g2.drawString(s, rx - g2.getFontMetrics().stringWidth(s), y);
        }

        private static void drawQrCode(Graphics2D g2, String payload, int ox, int oy, int size) {
            int grid = 19, cell = size / grid;
            long seed = payload.hashCode() * 31L + payload.length();
            g2.setColor(new Color(17, 24, 39));
            for (int r = 0; r < grid; r++) {
                for (int c = 0; c < grid; c++) {
                    if ((r < 6 && c < 6) || (r < 6 && c >= grid - 6) || (r >= grid - 6 && c < 6)) {
                        int lr = r >= grid - 6 ? r - (grid - 6) : r;
                        int lc = c >= grid - 6 ? c - (grid - 6) : c;
                        if (lr == 0 || lr == 5 || lc == 0 || lc == 5 || (lr >= 2 && lr <= 3 && lc >= 2 && lc <= 3))
                            g2.fillRect(ox + c * cell, oy + r * cell, cell, cell);
                    } else {
                        seed = (seed * 6364136223846793005L + 1442695040888963407L);
                        if (((seed >>> 32) & 1) == 1) g2.fillRect(ox + c * cell, oy + r * cell, cell, cell);
                    }
                }
            }
        }
    }

    static class FlatIcon implements Icon {
        enum Kind { LOGO, SEARCH, HOME, TX, INVOICE, EXCEL, REPORT, SETTINGS, MOON, AVATAR, USER, BUILDING, CALENDAR, HASH, COIN, PUZZLE, LAYERS, TRASH, PRINT, SEND }
        private final Kind k; private final Color col; private final int sz;
        FlatIcon(Kind k, Color col, int sz) { this.k = k; this.col = col; this.sz = sz; }
        @Override public int getIconWidth() { return sz; }
        @Override public int getIconHeight() { return sz; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(col);
            g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            int s = sz;
            switch (k) {
                case LOGO:
                    g2.fillRoundRect(x + 1, y + 1, s - 2, s - 2, 6, 6);
                    g2.setColor(Color.WHITE);
                    g2.drawRect(x + 6, y + 6, s - 12, s - 12);
                    break;
                case AVATAR:
                    g2.fillOval(x, y, s, s);
                    g2.setColor(Color.WHITE);
                    g2.fillOval(x + s / 3, y + s / 5, s / 3, s / 3);
                    g2.drawArc(x + s / 4, y + s / 2 + 2, s / 2, s / 3, 0, 180);
                    break;
                case SEARCH:
                    g2.drawOval(x + 2, y + 2, s - 6, s - 6);
                    g2.drawLine(x + s - 5, y + s - 5, x + s - 2, y + s - 2);
                    break;
                case HOME:
                    g2.drawPolygon(new int[]{x + 2, x + s / 2, x + s - 2}, new int[]{y + s / 2, y + 2, y + s / 2}, 3);
                    g2.drawRect(x + 4, y + s / 2, s - 8, s / 2 - 2);
                    break;
                case TX:
                    g2.drawLine(x + 4, y + 3, x + 4, y + s - 3);
                    g2.drawLine(x + s - 4, y + 3, x + s - 4, y + s - 3);
                    g2.drawLine(x + 2, y + 5, x + 6, y + 5);
                    g2.drawLine(x + s - 6, y + s - 5, x + s - 2, y + s - 5);
                    break;
                case INVOICE: case REPORT:
                    g2.drawRoundRect(x + 2, y + 1, s - 4, s - 2, 3, 3);
                    g2.drawLine(x + 5, y + 5, x + s - 5, y + 5);
                    g2.drawLine(x + 5, y + 9, x + s - 5, y + 9);
                    break;
                case EXCEL: case LAYERS:
                    g2.drawRect(x + 2, y + 2, s - 4, s - 4);
                    g2.drawLine(x + 2, y + s / 2, x + s - 2, y + s / 2);
                    g2.drawLine(x + s / 2, y + 2, x + s / 2, y + s - 2);
                    break;
                case SETTINGS:
                    g2.drawOval(x + 4, y + 4, s - 8, s - 8);
                    g2.drawOval(x + 2, y + 2, s - 4, s - 4);
                    break;
                case MOON:
                    g2.drawArc(x + 2, y + 2, s - 4, s - 4, 40, 260);
                    break;
                case USER:
                    g2.drawOval(x + s / 3, y + 2, s / 3, s / 3);
                    g2.drawArc(x + 2, y + s / 2 + 1, s - 4, s / 2, 0, 180);
                    break;
                case BUILDING:
                    g2.drawRect(x + 3, y + 2, s - 6, s - 4);
                    g2.drawLine(x + 6, y + 6, x + 6, y + 6);
                    g2.drawLine(x + s - 6, y + 6, x + s - 6, y + 6);
                    break;
                case CALENDAR:
                    g2.drawRect(x + 2, y + 3, s - 4, s - 5);
                    g2.drawLine(x + 2, y + 7, x + s - 2, y + 7);
                    break;
                case HASH:
                    g2.drawLine(x + 5, y + 2, x + 4, y + s - 2);
                    g2.drawLine(x + s - 4, y + 2, x + s - 5, y + s - 2);
                    g2.drawLine(x + 2, y + 5, x + s - 2, y + 5);
                    g2.drawLine(x + 2, y + s - 5, x + s - 2, y + s - 5);
                    break;
                case COIN:
                    g2.drawOval(x + 2, y + 2, s - 4, s - 4);
                    g2.drawLine(x + s / 2, y + 4, x + s / 2, y + s - 4);
                    break;
                case PUZZLE:
                    g2.drawRoundRect(x + 3, y + 3, s - 6, s - 6, 3, 3);
                    break;
                case TRASH:
                    g2.drawLine(x + 2, y + 4, x + s - 2, y + 4);
                    g2.drawRect(x + 4, y + 4, s - 8, s - 6);
                    break;
                case PRINT:
                    g2.drawRect(x + 3, y + 1, s - 6, 4);
                    g2.drawRect(x + 2, y + 5, s - 4, s - 7);
                    break;
                case SEND:
                    g2.drawPolygon(new int[]{x + 2, x + s - 2, x + 6}, new int[]{y + 2, y + s / 2, y + s - 2}, 3);
                    break;
            }
            g2.dispose();
        }
    }
}