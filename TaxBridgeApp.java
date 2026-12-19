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
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

public class TaxBridgeApp {

    // --- DESIGN SYSTEM PALETTE (Stripe / Polaris / Emerald Fintech) ---
    static final Color BG_CANVAS      = new Color(244, 246, 249); // #F4F6F9
    static final Color BG_CARD        = Color.WHITE;
    static final Color BG_HEADER      = new Color(15, 23, 42);    // Slate 900
    static final Color BG_TABLE_HEAD  = new Color(248, 250, 252); // Slate 50
    static final Color BG_ROW_SELECT  = new Color(236, 253, 245); // Soft Emerald tint
    static final Color BORDER_SUBTLE  = new Color(226, 232, 240); // Slate 200
    static final Color BORDER_INPUT   = new Color(203, 213, 225); // Slate 300
    static final Color TEXT_PRIMARY   = new Color(15, 23, 42);    // Slate 900
    static final Color TEXT_SECONDARY = new Color(100, 116, 139); // Slate 500
    static final Color TEXT_MUTED     = new Color(148, 163, 184); // Slate 400
    static final Color ACCENT_PRIMARY = new Color(5, 150, 105);   // Emerald 600
    static final Color ACCENT_HOVER   = new Color(4, 120, 87);    // Emerald 700
    static final Color PILL_GREEN_BG  = new Color(220, 252, 231);
    static final Color PILL_GREEN_FG  = new Color(22, 101, 52);
    static final Color PILL_AMBER_BG  = new Color(254, 243, 199);
    static final Color PILL_AMBER_FG  = new Color(146, 64, 14);

    // --- DOMAIN MODELS ---
    enum TaxCategory {
        STANDARD_17_5("Standard VAT (17.5%)", 0.175),
        ZERO_RATED("Zero-Rated (0%)", 0.0),
        EXEMPT("VAT Exempt (0%)", 0.0);

        final String label;
        final double rate;
        TaxCategory(String label, double rate) {
            this.label = label;
            this.rate = rate;
        }
        @Override public String toString() { return label; }
    }

    enum SyncStatus { VALIDATED, QUEUED_OFFLINE, FAILED }

    static class Invoice {
        String localId;
        String timestamp;
        String customerName;
        String customerTin;
        String itemDescription;
        int quantity;
        double unitPrice;
        TaxCategory taxCategory;
        double subtotal;
        double vatAmount;
        double total;
        SyncStatus status;
        String fiscalRef;
        String qrPayload;

        void calculateTotals() {
            this.subtotal = quantity * unitPrice;
            this.vatAmount = subtotal * taxCategory.rate;
            this.total = subtotal + vatAmount;
        }

        String toJsonPayload() {
            return "{\n" +
                   "  \"localInvoiceId\": \"" + escapeJson(localId) + "\",\n" +
                   "  \"issuedAt\": \"" + escapeJson(timestamp) + "\",\n" +
                   "  \"buyer\": {\n" +
                   "    \"name\": \"" + escapeJson(customerName) + "\",\n" +
                   "    \"tin\": \"" + escapeJson(customerTin.isEmpty() ? "B2C" : customerTin) + "\"\n" +
                   "  },\n" +
                   "  \"lineItems\": [{\n" +
                   "    \"description\": \"" + escapeJson(itemDescription) + "\",\n" +
                   "    \"quantity\": " + quantity + ",\n" +
                   "    \"unitPriceMWK\": " + String.format("%.2f", unitPrice) + ",\n" +
                   "    \"taxCategory\": \"" + taxCategory.name() + "\"\n" +
                   "  }],\n" +
                   "  \"totals\": {\n" +
                   "    \"subtotalMWK\": " + String.format("%.2f", subtotal) + ",\n" +
                   "    \"vatMWK\": " + String.format("%.2f", vatAmount) + ",\n" +
                   "    \"grandTotalMWK\": " + String.format("%.2f", total) + "\n" +
                   "  }\n" +
                   "}";
        }
    }

    static class FiscalResponse {
        boolean success;
        String fiscalRef;
        String qrPayload;
    }

    // --- TAX AUTHORITY API CLIENT ---
    interface TaxAuthorityClient {
        FiscalResponse submitInvoice(Invoice inv) throws IOException;
        void setOfflineSimulated(boolean offline);
        boolean isOfflineSimulated();
    }

    static class EISTaxClient implements TaxAuthorityClient {
        private boolean offlineSimulated = false;
        private final HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        private static final String LIVE_ENDPOINT = "https://dev-eis-portal.mra.mw/api/v1/invoices";
        private static final boolean USE_LIVE_API = false;

        @Override public void setOfflineSimulated(boolean offline) { this.offlineSimulated = offline; }
        @Override public boolean isOfflineSimulated() { return offlineSimulated; }

        @Override
        public FiscalResponse submitInvoice(Invoice inv) throws IOException {
            if (offlineSimulated) throw new IOException("Offline mode active");

            if (USE_LIVE_API) {
                try {
                    HttpRequest req = HttpRequest.newBuilder()
                            .uri(URI.create(LIVE_ENDPOINT))
                            .timeout(Duration.ofSeconds(10))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(inv.toJsonPayload()))
                            .build();
                    HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                    if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                        FiscalResponse ok = new FiscalResponse();
                        ok.success = true;
                        ok.fiscalRef = "LIVE-" + resp.statusCode();
                        ok.qrPayload = resp.body();
                        return ok;
                    }
                    throw new IOException("HTTP " + resp.statusCode());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted");
                }
            }

            FiscalResponse sim = new FiscalResponse();
            sim.success = true;
            String shortCode = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            sim.fiscalRef = "MW-EIS-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyMMdd")) + "-" + shortCode;
            sim.qrPayload = "https://eis-portal.mra.mw/verify?ref=" + sim.fiscalRef +
                            "&tin=" + (inv.customerTin.isEmpty() ? "B2C" : inv.customerTin) +
                            "&amt=" + String.format("%.2f", inv.total);
            return sim;
        }
    }

    // --- APP STATE ---
    private static final Path STORE_FILE = Paths.get("eis_ledger.db");
    private static final List<Invoice> ledger = new ArrayList<>();
    private static final TaxAuthorityClient taxClient = new EISTaxClient();
    private static Invoice selectedInvoice = null;

    // --- UI REFERENCES ---
    private static JFrame frame;
    private static DefaultTableModel tableModel;
    private static TableRowSorter<DefaultTableModel> rowSorter;
    private static JTable ledgerTable;
    private static JLabel kpiSalesVal, kpiVatVal, kpiValidVal, kpiQueueVal;
    private static JLabel toastLabel;
    private static RoundedButton syncBtn, offlineBtn;
    private static ReceiptCanvas receiptCanvas;
    private static JTextArea jsonArea;
    private static CardLayout inspectorCards;
    private static JPanel inspectorCardHolder;

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {}
            loadLedgerFromDisk();
            buildAndShowUI();
            refreshUI();
            if (!ledger.isEmpty()) ledgerTable.setRowSelectionInterval(0, 0);
        });
    }

    private static void buildAndShowUI() {
        frame = new JFrame("TaxBridge EIS — Compliance & Fiscal Invoicing");
        frame.setSize(1300, 780);
        frame.setMinimumSize(new Dimension(1080, 680));
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setLocationRelativeTo(null);
        frame.getContentPane().setBackground(BG_CANVAS);
        frame.setLayout(new BorderLayout());

        // 1. TWO-TIER TOP BAR (Header + Action Ribbon)
        JPanel topWrapper = new JPanel(new BorderLayout());
        topWrapper.add(createBrandHeaderBar(), BorderLayout.NORTH);
        topWrapper.add(createActionRibbonBar(), BorderLayout.SOUTH);
        frame.add(topWrapper, BorderLayout.NORTH);

        // 2. MAIN WORKSPACE
        JPanel mainBody = new JPanel(new BorderLayout(14, 14));
        mainBody.setBackground(BG_CANVAS);
        mainBody.setBorder(new EmptyBorder(14, 16, 14, 16));

        // Top KPI Strip
        mainBody.add(createKpiStrip(), BorderLayout.NORTH);

        // Center Content: Left Form | Center Table | Right Receipt Card
        JPanel centerGrid = new JPanel(new BorderLayout(14, 0));
        centerGrid.setOpaque(false);
        centerGrid.add(createInvoiceFormCard(), BorderLayout.WEST);

        JSplitPane rightSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, createLedgerCard(), createInspectorCard());
        rightSplit.setResizeWeight(0.63);
        rightSplit.setBorder(null);
        rightSplit.setOpaque(false);
        rightSplit.setDividerSize(8);

        centerGrid.add(rightSplit, BorderLayout.CENTER);
        mainBody.add(centerGrid, BorderLayout.CENTER);

        frame.add(mainBody, BorderLayout.CENTER);
        frame.setVisible(true);
    }

    // --- TIER 1: BRAND & SYNC HEADER ---
    private static JPanel createBrandHeaderBar() {
        JPanel bar = new JPanel(new BorderLayout());
        bar.setBackground(BG_HEADER);
        bar.setBorder(new EmptyBorder(10, 18, 10, 18));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        left.setOpaque(false);

        JLabel logoDot = new JLabel(new VectorIcon(VectorIcon.Type.SHIELD, ACCENT_PRIMARY, 18));
        JLabel title = new JLabel("TaxBridge");
        title.setForeground(Color.WHITE);
        title.setFont(new Font("SansSerif", Font.BOLD, 16));

        JLabel badge = new JLabel(" MRA EIS · 17.5% VAT ");
        badge.setOpaque(true);
        badge.setBackground(new Color(30, 41, 59));
        badge.setForeground(new Color(110, 231, 183));
        badge.setFont(new Font("SansSerif", Font.BOLD, 11));
        badge.setBorder(new EmptyBorder(3, 7, 3, 7));

        toastLabel = new JLabel("");
        toastLabel.setForeground(new Color(148, 163, 184));
        toastLabel.setFont(new Font("SansSerif", Font.PLAIN, 12));

        left.add(logoDot);
        left.add(title);
        left.add(badge);
        left.add(Box.createHorizontalStrut(12));
        left.add(toastLabel);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        right.setOpaque(false);

        offlineBtn = new RoundedButton("● ONLINE · EIS Ready", new Color(30, 41, 59), new Color(110, 231, 183), new Color(51, 65, 85));
        offlineBtn.addActionListener(e -> {
            boolean nextOffline = !taxClient.isOfflineSimulated();
            taxClient.setOfflineSimulated(nextOffline);
            if (nextOffline) {
                offlineBtn.setText("● OFFLINE · Queuing");
                offlineBtn.setColors(new Color(69, 26, 3), new Color(253, 230, 138), new Color(120, 53, 15));
                showToast("Offline mode enabled — invoices will queue safely on disk.");
            } else {
                offlineBtn.setText("● ONLINE · EIS Ready");
                offlineBtn.setColors(new Color(30, 41, 59), new Color(110, 231, 183), new Color(51, 65, 85));
                showToast("Connection restored — ready to sync.");
            }
        });

        syncBtn = new RoundedButton("Sync Queue (0)", ACCENT_PRIMARY, Color.WHITE, ACCENT_HOVER);
        syncBtn.setIcon(new VectorIcon(VectorIcon.Type.SYNC, Color.WHITE, 13));
        syncBtn.addActionListener(e -> syncOfflineQueue());

        right.add(offlineBtn);
        right.add(syncBtn);

        bar.add(left, BorderLayout.WEST);
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    // --- TIER 2: EXCEL-STYLE TOP ACTION RIBBON ---
    private static JPanel createActionRibbonBar() {
        JPanel ribbon = new JPanel(new BorderLayout(12, 0));
        ribbon.setBackground(BG_CARD);
        ribbon.setBorder(new CompoundBorder(
                new MatteBorder(0, 0, 1, 0, BORDER_SUBTLE),
                new EmptyBorder(8, 16, 8, 16)
        ));

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        actions.setOpaque(false);

        // Group 1: Output & Printing
        RoundedButton printBtn = createToolbarBtn("Print Receipt", VectorIcon.Type.PRINT);
        printBtn.addActionListener(e -> printSelectedReceipt());

        RoundedButton copyJsonBtn = createToolbarBtn("Copy JSON", VectorIcon.Type.COPY);
        copyJsonBtn.addActionListener(e -> copySelectedJson());

        // Group 2: Excel & Data
        RoundedButton importBtn = createToolbarBtn("Import Excel CSV", VectorIcon.Type.UPLOAD);
        importBtn.addActionListener(e -> importCsvBatch());

        RoundedButton exportBtn = createToolbarBtn("Export Ledger CSV", VectorIcon.Type.DOWNLOAD);
        exportBtn.addActionListener(e -> exportLedgerCsv());

        RoundedButton sampleBtn = createToolbarBtn("Sample CSV", VectorIcon.Type.FILE);
        sampleBtn.addActionListener(e -> createSampleCsv());

        actions.add(printBtn);
        actions.add(copyJsonBtn);
        actions.add(createRibbonDivider());
        actions.add(importBtn);
        actions.add(exportBtn);
        actions.add(sampleBtn);

        // Live Search Input on Right
        JPanel searchWrap = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        searchWrap.setOpaque(false);
        ModernTextField searchField = new ModernTextField("Search buyer, TIN, or ref...");
        searchField.setPreferredSize(new Dimension(240, 32));
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            void filter() {
                String q = searchField.getText().trim();
                if (q.isEmpty()) {
                    rowSorter.setRowFilter(null);
                } else {
                    rowSorter.setRowFilter(RowFilter.regexFilter("(?i)" + Pattern.quote(q)));
                }
            }
            @Override public void insertUpdate(DocumentEvent e) { filter(); }
            @Override public void removeUpdate(DocumentEvent e) { filter(); }
            @Override public void changedUpdate(DocumentEvent e) { filter(); }
        });
        searchWrap.add(searchField);

        ribbon.add(actions, BorderLayout.WEST);
        ribbon.add(searchWrap, BorderLayout.EAST);
        return ribbon;
    }

    private static RoundedButton createToolbarBtn(String text, VectorIcon.Type iconType) {
        RoundedButton btn = new RoundedButton(text, new Color(248, 250, 252), TEXT_PRIMARY, new Color(241, 245, 249));
        btn.setBorderColor(BORDER_SUBTLE);
        btn.setIcon(new VectorIcon(iconType, TEXT_SECONDARY, 13));
        btn.setFont(new Font("SansSerif", Font.PLAIN, 12));
        return btn;
    }

    private static JComponent createRibbonDivider() {
        JPanel div = new JPanel();
        div.setPreferredSize(new Dimension(1, 22));
        div.setBackground(BORDER_SUBTLE);
        JPanel pad = new JPanel(new FlowLayout(FlowLayout.CENTER, 6, 0));
        pad.setOpaque(false);
        pad.add(div);
        return pad;
    }

    // --- KPI METRIC CARDS ---
    private static JPanel createKpiStrip() {
        JPanel strip = new JPanel(new GridLayout(1, 4, 14, 0));
        strip.setOpaque(false);

        kpiSalesVal = new JLabel("MWK 0.00");
        kpiVatVal   = new JLabel("MWK 0.00");
        kpiValidVal = new JLabel("0");
        kpiQueueVal = new JLabel("0");

        strip.add(buildKpiCard("GROSS SALES (INCL. VAT)", kpiSalesVal, TEXT_PRIMARY, "Total billed revenue"));
        strip.add(buildKpiCard("OUTPUT VAT (17.5%)", kpiVatVal, ACCENT_PRIMARY, "Payable to MRA EIS"));
        strip.add(buildKpiCard("FISCALIZED INVOICES", kpiValidVal, PILL_GREEN_FG, "QR & Ref verified"));
        strip.add(buildKpiCard("PENDING OFFLINE SYNC", kpiQueueVal, PILL_AMBER_FG, "Stored safely on disk"));

        return strip;
    }

    private static JPanel buildKpiCard(String title, JLabel valueLabel, Color accent, String subtitle) {
        RoundedCardPanel card = new RoundedCardPanel(12);
        card.setLayout(new BorderLayout(0, 4));
        card.setBorder(new EmptyBorder(12, 16, 12, 16));

        JLabel titleLbl = new JLabel(title);
        titleLbl.setFont(new Font("SansSerif", Font.BOLD, 10));
        titleLbl.setForeground(TEXT_SECONDARY);

        valueLabel.setFont(new Font("SansSerif", Font.BOLD, 20));
        valueLabel.setForeground(accent);

        JLabel subLbl = new JLabel(subtitle);
        subLbl.setFont(new Font("SansSerif", Font.PLAIN, 11));
        subLbl.setForeground(TEXT_MUTED);

        card.add(titleLbl, BorderLayout.NORTH);
        card.add(valueLabel, BorderLayout.CENTER);
        card.add(subLbl, BorderLayout.SOUTH);
        return card;
    }

    // --- LEFT PANEL: MODERN INVOICE BUILDER CARD ---
    private static JPanel createInvoiceFormCard() {
        RoundedCardPanel card = new RoundedCardPanel(12);
        card.setPreferredSize(new Dimension(295, 0));
        card.setLayout(new BorderLayout(0, 12));
        card.setBorder(new EmptyBorder(16, 16, 16, 16));

        JLabel heading = new JLabel("New Fiscal Invoice");
        heading.setFont(new Font("SansSerif", Font.BOLD, 15));
        heading.setForeground(TEXT_PRIMARY);

        JPanel fields = new JPanel();
        fields.setOpaque(false);
        fields.setLayout(new BoxLayout(fields, BoxLayout.Y_AXIS));

        ModernTextField buyerField = new ModernTextField("e.g. Lilongwe Hardware Ltd");
        ModernTextField tinField   = new ModernTextField("Optional for B2C");
        ModernTextField itemField  = new ModernTextField("e.g. Portland Cement 50kg");
        ModernTextField qtyField   = new ModernTextField("1");
        qtyField.setText("1");
        ModernTextField priceField = new ModernTextField("0.00");
        JComboBox<TaxCategory> taxBox = new JComboBox<>(TaxCategory.values());
        taxBox.setBackground(Color.WHITE);
        taxBox.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        taxBox.setAlignmentX(Component.LEFT_ALIGNMENT);

        // Live VAT calculation preview label inside the form
        JLabel liveCalcLabel = new JLabel("Total: MWK 0.00 (incl. VAT)");
        liveCalcLabel.setFont(new Font("SansSerif", Font.BOLD, 12));
        liveCalcLabel.setForeground(ACCENT_PRIMARY);
        liveCalcLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        Runnable updatePreviewCalc = () -> {
            try {
                int q = Integer.parseInt(qtyField.getText().trim());
                double p = Double.parseDouble(priceField.getText().trim());
                TaxCategory c = (TaxCategory) taxBox.getSelectedItem();
                double tot = (q * p) * (1.0 + c.rate);
                liveCalcLabel.setText(String.format("Total: MWK %,.2f", tot));
            } catch (Exception ex) {
                liveCalcLabel.setText("Total: MWK 0.00");
            }
        };

        DocumentListener calcListener = new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { updatePreviewCalc.run(); }
            @Override public void removeUpdate(DocumentEvent e) { updatePreviewCalc.run(); }
            @Override public void changedUpdate(DocumentEvent e) { updatePreviewCalc.run(); }
        };
        qtyField.getDocument().addDocumentListener(calcListener);
        priceField.getDocument().addDocumentListener(calcListener);
        taxBox.addActionListener(e -> updatePreviewCalc.run());

        addLabeledField(fields, "Buyer / Company Name", buyerField);
        addLabeledField(fields, "Buyer TIN", tinField);
        addLabeledField(fields, "Item or Service", itemField);
        addLabeledField(fields, "Quantity", qtyField);
        addLabeledField(fields, "Unit Price (MWK excl. VAT)", priceField);

        JLabel taxLbl = new JLabel("Tax Rate");
        taxLbl.setFont(new Font("SansSerif", Font.BOLD, 11));
        taxLbl.setForeground(TEXT_SECONDARY);
        taxLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
        fields.add(taxLbl);
        fields.add(Box.createVerticalStrut(4));
        fields.add(taxBox);
        fields.add(Box.createVerticalStrut(12));
        fields.add(liveCalcLabel);

        RoundedButton issueBtn = new RoundedButton("Issue & Fiscalize", ACCENT_PRIMARY, Color.WHITE, ACCENT_HOVER);
        issueBtn.setFont(new Font("SansSerif", Font.BOLD, 13));
        issueBtn.setPreferredSize(new Dimension(0, 40));
        issueBtn.addActionListener(e -> {
            try {
                String buyer = buyerField.getText().trim();
                String item = itemField.getText().trim();
                if (buyer.isEmpty() || item.isEmpty()) {
                    JOptionPane.showMessageDialog(frame, "Buyer name and item description are required.");
                    return;
                }
                int qty = Integer.parseInt(qtyField.getText().trim());
                double price = Double.parseDouble(priceField.getText().trim());
                if (qty <= 0 || price < 0) throw new NumberFormatException();

                Invoice inv = buildInvoice(buyer, tinField.getText().trim(), item, qty, price, (TaxCategory) taxBox.getSelectedItem());
                processAndStoreInvoice(inv);

                buyerField.setText("");
                tinField.setText("");
                itemField.setText("");
                qtyField.setText("1");
                priceField.setText("");
                showToast("Issued " + inv.localId + " (" + inv.status + ")");
            } catch (NumberFormatException ex) {
                JOptionPane.showMessageDialog(frame, "Enter a valid positive Quantity and Unit Price.", "Input Error", JOptionPane.WARNING_MESSAGE);
            }
        });

        card.add(heading, BorderLayout.NORTH);
        card.add(fields, BorderLayout.CENTER);
        card.add(issueBtn, BorderLayout.SOUTH);
        return card;
    }

    private static void addLabeledField(JPanel parent, String label, JComponent field) {
        JLabel lbl = new JLabel(label);
        lbl.setFont(new Font("SansSerif", Font.BOLD, 11));
        lbl.setForeground(TEXT_SECONDARY);
        lbl.setAlignmentX(Component.LEFT_ALIGNMENT);

        field.setMaximumSize(new Dimension(Integer.MAX_VALUE, 35));
        field.setAlignmentX(Component.LEFT_ALIGNMENT);

        parent.add(lbl);
        parent.add(Box.createVerticalStrut(4));
        parent.add(field);
        parent.add(Box.createVerticalStrut(10));
    }

    // --- CENTER PANEL: STRIPE-STYLE LEDGER TABLE ---
    private static JPanel createLedgerCard() {
        RoundedCardPanel card = new RoundedCardPanel(12);
        card.setLayout(new BorderLayout(0, 8));
        card.setBorder(new EmptyBorder(14, 14, 14, 14));

        JLabel title = new JLabel("Fiscal Invoice Ledger");
        title.setFont(new Font("SansSerif", Font.BOLD, 15));
        title.setForeground(TEXT_PRIMARY);
        card.add(title, BorderLayout.NORTH);

        String[] cols = {"Invoice", "Time", "Buyer", "TIN", "Subtotal", "VAT (17.5%)", "Total (MWK)", "Status", "Fiscal Ref"};
        tableModel = new DefaultTableModel(cols, 0) {
            @Override public boolean isCellEditable(int row, int col) { return false; }
        };

        ledgerTable = new JTable(tableModel);
        rowSorter = new TableRowSorter<>(tableModel);
        ledgerTable.setRowSorter(rowSorter);

        ledgerTable.setRowHeight(40);
        ledgerTable.setShowVerticalLines(false);
        ledgerTable.setShowHorizontalLines(true);
        ledgerTable.setGridColor(new Color(241, 245, 249));
        ledgerTable.setSelectionBackground(BG_ROW_SELECT);
        ledgerTable.setSelectionForeground(TEXT_PRIMARY);
        ledgerTable.setIntercellSpacing(new Dimension(0, 1));
        ledgerTable.setFont(new Font("SansSerif", Font.PLAIN, 12));
        ledgerTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);

        // Header styling
        JTableHeader header = ledgerTable.getTableHeader();
        header.setPreferredSize(new Dimension(0, 36));
        header.setReorderingAllowed(false);
        header.setDefaultRenderer(new ModernHeaderRenderer());

        // Cell renderers (padding, right-aligned numbers, status pills)
        ModernCellRenderer textRenderer = new ModernCellRenderer(SwingConstants.LEFT, false);
        ModernCellRenderer moneyRenderer = new ModernCellRenderer(SwingConstants.RIGHT, true);
        StatusPillRenderer statusRenderer = new StatusPillRenderer();

        for (int i = 0; i < cols.length; i++) {
            TableColumn col = ledgerTable.getColumnModel().getColumn(i);
            if (i == 4 || i == 5 || i == 6) {
                col.setCellRenderer(moneyRenderer);
            } else if (i == 7) {
                col.setCellRenderer(statusRenderer);
                col.setPreferredWidth(110);
            } else {
                col.setCellRenderer(textRenderer);
            }
        }

        ledgerTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) updateSelectedInspector();
        });

        JScrollPane scroll = new JScrollPane(ledgerTable);
        scroll.setBorder(new LineBorder(BORDER_SUBTLE, 1));
        scroll.getViewport().setBackground(Color.WHITE);
        card.add(scroll, BorderLayout.CENTER);
        return card;
    }

    // --- RIGHT PANEL: PAPER RECEIPT + QR CODE & JSON INSPECTOR ---
    private static JPanel createInspectorCard() {
        RoundedCardPanel card = new RoundedCardPanel(12);
        card.setPreferredSize(new Dimension(330, 0));
        card.setLayout(new BorderLayout(0, 10));
        card.setBorder(new EmptyBorder(14, 14, 14, 14));

        // Top Toggle Bar: [ Receipt ] [ EIS JSON ]
        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);

        JPanel tabs = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        tabs.setOpaque(false);
        RoundedButton tabReceipt = new RoundedButton("Receipt Preview", BG_HEADER, Color.WHITE, BG_HEADER);
        RoundedButton tabJson = new RoundedButton("EIS JSON", new Color(241, 245, 249), TEXT_PRIMARY, BORDER_SUBTLE);

        tabReceipt.addActionListener(e -> {
            inspectorCards.show(inspectorCardHolder, "RECEIPT");
            tabReceipt.setColors(BG_HEADER, Color.WHITE, BG_HEADER);
            tabJson.setColors(new Color(241, 245, 249), TEXT_PRIMARY, BORDER_SUBTLE);
        });
        tabJson.addActionListener(e -> {
            inspectorCards.show(inspectorCardHolder, "JSON");
            tabJson.setColors(BG_HEADER, Color.WHITE, BG_HEADER);
            tabReceipt.setColors(new Color(241, 245, 249), TEXT_PRIMARY, BORDER_SUBTLE);
        });

        tabs.add(tabReceipt);
        tabs.add(tabJson);

        RoundedButton quickPrint = new RoundedButton("Print", ACCENT_PRIMARY, Color.WHITE, ACCENT_HOVER);
        quickPrint.setIcon(new VectorIcon(VectorIcon.Type.PRINT, Color.WHITE, 12));
        quickPrint.addActionListener(e -> printSelectedReceipt());

        header.add(tabs, BorderLayout.WEST);
        header.add(quickPrint, BorderLayout.EAST);

        // Card views
        inspectorCards = new CardLayout();
        inspectorCardHolder = new JPanel(inspectorCards);
        inspectorCardHolder.setOpaque(false);

        receiptCanvas = new ReceiptCanvas();
        JScrollPane receiptScroll = new JScrollPane(receiptCanvas);
        receiptScroll.setBorder(new LineBorder(BORDER_SUBTLE, 1));
        receiptScroll.getViewport().setBackground(new Color(241, 245, 249));

        jsonArea = new JTextArea();
        jsonArea.setEditable(false);
        jsonArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
        jsonArea.setForeground(new Color(30, 41, 59));
        jsonArea.setBorder(new EmptyBorder(10, 10, 10, 10));
        JScrollPane jsonScroll = new JScrollPane(jsonArea);
        jsonScroll.setBorder(new LineBorder(BORDER_SUBTLE, 1));

        inspectorCardHolder.add(receiptScroll, "RECEIPT");
        inspectorCardHolder.add(jsonScroll, "JSON");

        card.add(header, BorderLayout.NORTH);
        card.add(inspectorCardHolder, BorderLayout.CENTER);
        return card;
    }

    // --- BUSINESS LOGIC ---
    private static Invoice buildInvoice(String buyer, String tin, String item, int qty, double price, TaxCategory cat) {
        Invoice inv = new Invoice();
        inv.localId = "INV-" + (ledger.size() + 1001);
        inv.timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        inv.customerName = sanitize(buyer);
        inv.customerTin = sanitize(tin);
        inv.itemDescription = sanitize(item);
        inv.quantity = qty;
        inv.unitPrice = price;
        inv.taxCategory = cat;
        inv.calculateTotals();
        return inv;
    }

    private static void processAndStoreInvoice(Invoice inv) {
        try {
            FiscalResponse resp = taxClient.submitInvoice(inv);
            inv.status = SyncStatus.VALIDATED;
            inv.fiscalRef = resp.fiscalRef;
            inv.qrPayload = resp.qrPayload;
        } catch (IOException err) {
            inv.status = SyncStatus.QUEUED_OFFLINE;
            inv.fiscalRef = "PENDING-SYNC";
            inv.qrPayload = "OFFLINE-QUEUE:" + inv.localId;
        }
        ledger.add(0, inv);
        saveLedgerToDisk();
        refreshUI();
        if (ledgerTable.getRowCount() > 0) ledgerTable.setRowSelectionInterval(0, 0);
    }

    private static void syncOfflineQueue() {
        if (taxClient.isOfflineSimulated()) {
            JOptionPane.showMessageDialog(frame, "Switch back to ONLINE mode before syncing!", "Offline Mode", JOptionPane.WARNING_MESSAGE);
            return;
        }
        int synced = 0;
        for (Invoice inv : ledger) {
            if (inv.status == SyncStatus.QUEUED_OFFLINE) {
                try {
                    FiscalResponse resp = taxClient.submitInvoice(inv);
                    inv.status = SyncStatus.VALIDATED;
                    inv.fiscalRef = resp.fiscalRef;
                    inv.qrPayload = resp.qrPayload;
                    synced++;
                } catch (IOException ex) {
                    JOptionPane.showMessageDialog(frame, "Sync interrupted: " + ex.getMessage());
                    break;
                }
            }
        }
        saveLedgerToDisk();
        refreshUI();
        showToast("Synced " + synced + " queued invoice(s) to EIS.");
    }

    // --- PRINTING, CLIPBOARD & EXCEL CSV ACTIONS ---
    private static void printSelectedReceipt() {
        if (selectedInvoice == null) {
            JOptionPane.showMessageDialog(frame, "Select an invoice from the ledger first.");
            return;
        }
        PrinterJob job = PrinterJob.getPrinterJob();
        job.setJobName("TaxBridge Receipt - " + selectedInvoice.localId);
        job.setPrintable((graphics, pageFormat, pageIndex) -> {
            if (pageIndex > 0) return Printable.NO_SUCH_PAGE;
            Graphics2D g2 = (Graphics2D) graphics;
            g2.translate(pageFormat.getImageableX() + 20, pageFormat.getImageableY() + 20);
            ReceiptCanvas.paintReceipt(g2, selectedInvoice, 320);
            return Printable.PAGE_EXISTS;
        });

        if (job.printDialog()) {
            try {
                job.print();
                showToast("Sent " + selectedInvoice.localId + " to printer.");
            } catch (PrinterException ex) {
                JOptionPane.showMessageDialog(frame, "Print failed: " + ex.getMessage(), "Print Error", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    private static void copySelectedJson() {
        if (selectedInvoice == null) {
            JOptionPane.showMessageDialog(frame, "Select an invoice first.");
            return;
        }
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(selectedInvoice.toJsonPayload()), null);
        showToast("Copied EIS JSON for " + selectedInvoice.localId + " to clipboard.");
    }

    private static void exportLedgerCsv() {
        if (ledger.isEmpty()) {
            JOptionPane.showMessageDialog(frame, "Ledger is empty.");
            return;
        }
        JFileChooser chooser = new JFileChooser(new File("."));
        chooser.setSelectedFile(new File("taxbridge_ledger_export.csv"));
        if (chooser.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) return;

        List<String> lines = new ArrayList<>();
        lines.add("InvoiceID,Timestamp,BuyerName,BuyerTIN,Item,Qty,UnitPriceMWK,TaxCategory,SubtotalMWK,VAT_MWK,TotalMWK,Status,FiscalRef");
        for (Invoice i : ledger) {
            lines.add(String.join(",",
                    csvSafe(i.localId), csvSafe(i.timestamp), csvSafe(i.customerName),
                    csvSafe(i.customerTin), csvSafe(i.itemDescription), String.valueOf(i.quantity),
                    String.format("%.2f", i.unitPrice), i.taxCategory.name(),
                    String.format("%.2f", i.subtotal), String.format("%.2f", i.vatAmount),
                    String.format("%.2f", i.total), i.status.name(), csvSafe(i.fiscalRef)));
        }
        try {
            Files.write(chooser.getSelectedFile().toPath(), lines, StandardCharsets.UTF_8);
            showToast("Exported " + ledger.size() + " rows to CSV.");
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(frame, "Export failed: " + ex.getMessage());
        }
    }

    private static void createSampleCsv() {
        Path sample = Paths.get("sample_excel_sales.csv");
        String content =
                "BuyerName,BuyerTIN,ItemDescription,Qty,UnitPriceMWK,TaxType\n" +
                "Lilongwe Hardware Ltd,30048192,Cement 50kg Bags,40,22500,STANDARD_17_5\n" +
                "Kamuzu Pharmacy,30119402,Paracetamol Box 100s,15,4500,EXEMPT\n" +
                "Walk-in Customer,,Solar LED Lamp,2,18000,STANDARD_17_5\n";
        try {
            Files.writeString(sample, content, StandardCharsets.UTF_8);
            showToast("Created sample_excel_sales.csv");
            JOptionPane.showMessageDialog(frame, "Created: " + sample.toAbsolutePath());
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(frame, "Error: " + ex.getMessage());
        }
    }

    private static void importCsvBatch() {
        JFileChooser chooser = new JFileChooser(new File("."));
        if (chooser.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) return;
        int count = 0;
        try (BufferedReader br = Files.newBufferedReader(chooser.getSelectedFile().toPath(), StandardCharsets.UTF_8)) {
            String line;
            boolean header = true;
            while ((line = br.readLine()) != null) {
                if (header) { header = false; continue; }
                if (line.trim().isEmpty()) continue;
                String[] parts = line.split(",", -1);
                if (parts.length < 6) continue;
                processAndStoreInvoice(buildInvoice(
                        parts[0].trim(), parts[1].trim(), parts[2].trim(),
                        Integer.parseInt(parts[3].trim()), Double.parseDouble(parts[4].trim()),
                        TaxCategory.valueOf(parts[5].trim())));
                count++;
            }
            showToast("Imported & processed " + count + " Excel rows.");
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(frame, "Import error: " + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    // --- UI STATE UPDATES ---
    private static void refreshUI() {
        tableModel.setRowCount(0);
        double totalSales = 0, totalVat = 0;
        int validated = 0, queued = 0;

        for (Invoice inv : ledger) {
            totalSales += inv.total;
            totalVat += inv.vatAmount;
            if (inv.status == SyncStatus.VALIDATED) validated++;
            if (inv.status == SyncStatus.QUEUED_OFFLINE) queued++;

            tableModel.addRow(new Object[]{
                    inv.localId, inv.timestamp, inv.customerName,
                    inv.customerTin.isEmpty() ? "B2C" : inv.customerTin,
                    String.format("%,.2f", inv.subtotal),
                    String.format("%,.2f", inv.vatAmount),
                    String.format("%,.2f", inv.total),
                    inv.status, inv.fiscalRef
            });
        }

        kpiSalesVal.setText(String.format("MWK %,.2f", totalSales));
        kpiVatVal.setText(String.format("MWK %,.2f", totalVat));
        kpiValidVal.setText(String.valueOf(validated));
        kpiQueueVal.setText(String.valueOf(queued));

        syncBtn.setText("Sync Queue (" + queued + ")");
        syncBtn.setEnabled(queued > 0);
    }

    private static void updateSelectedInspector() {
        int viewRow = ledgerTable.getSelectedRow();
        if (viewRow < 0) return;
        int modelRow = ledgerTable.convertRowIndexToModel(viewRow);
        if (modelRow < 0 || modelRow >= ledger.size()) return;

        selectedInvoice = ledger.get(modelRow);
        receiptCanvas.setInvoice(selectedInvoice);
        jsonArea.setText(selectedInvoice.toJsonPayload());
        jsonArea.setCaretPosition(0);
    }

    private static void showToast(String msg) {
        toastLabel.setText("· " + msg);
    }

    // --- DISK PERSISTENCE ---
    private static void saveLedgerToDisk() {
        List<String> lines = new ArrayList<>();
        for (Invoice i : ledger) {
            lines.add(String.join("|",
                    i.localId, i.timestamp, i.customerName, i.customerTin,
                    i.itemDescription, String.valueOf(i.quantity), String.valueOf(i.unitPrice),
                    i.taxCategory.name(), i.status.name(), i.fiscalRef, i.qrPayload));
        }
        try { Files.write(STORE_FILE, lines, StandardCharsets.UTF_8); } catch (IOException ignored) {}
    }

    private static void loadLedgerFromDisk() {
        if (!Files.exists(STORE_FILE)) return;
        try {
            for (String line : Files.readAllLines(STORE_FILE, StandardCharsets.UTF_8)) {
                String[] p = line.split("\\|", -1);
                if (p.length < 11) continue;
                Invoice i = new Invoice();
                i.localId = p[0]; i.timestamp = p[1]; i.customerName = p[2]; i.customerTin = p[3];
                i.itemDescription = p[4]; i.quantity = Integer.parseInt(p[5]); i.unitPrice = Double.parseDouble(p[6]);
                i.taxCategory = TaxCategory.valueOf(p[7]); i.status = SyncStatus.valueOf(p[8]);
                i.fiscalRef = p[9]; i.qrPayload = p[10];
                i.calculateTotals();
                ledger.add(i);
            }
        } catch (Exception ignored) {}
    }

    private static String sanitize(String s) { return s.replace("|", "-").replace("\n", " "); }
    private static String escapeJson(String s) { return s.replace("\\", "\\\\").replace("\"", "\\\""); }
    private static String csvSafe(String s) { return "\"" + s.replace("\"", "\"\"") + "\""; }

    // =========================================================================
    // CUSTOM MODERN SWING COMPONENTS (Cards, Pills, Inputs, Receipt + QR)
    // =========================================================================

    static class RoundedCardPanel extends JPanel {
        private final int radius;
        RoundedCardPanel(int radius) {
            this.radius = radius;
            setOpaque(false);
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(BG_CARD);
            g2.fill(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, radius, radius));
            g2.setColor(BORDER_SUBTLE);
            g2.draw(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, radius, radius));
            g2.dispose();
            super.paintComponent(g);
        }
    }

    static class RoundedButton extends JButton {
        private Color bg, fg, hoverBg, borderCol;
        private boolean hovered = false;

        RoundedButton(String text, Color bg, Color fg, Color hoverBg) {
            super(text);
            this.bg = bg; this.fg = fg; this.hoverBg = hoverBg;
            setContentAreaFilled(false);
            setFocusPainted(false);
            setBorderPainted(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setFont(new Font("SansSerif", Font.BOLD, 12));
            setBorder(new EmptyBorder(7, 13, 7, 13));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hovered = false; repaint(); }
            });
        }

        void setColors(Color bg, Color fg, Color hoverBg) {
            this.bg = bg; this.fg = fg; this.hoverBg = hoverBg;
            repaint();
        }
        void setBorderColor(Color c) { this.borderCol = c; }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Color fill = !isEnabled() ? new Color(203, 213, 225) : (hovered ? hoverBg : bg);
            g2.setColor(fill);
            g2.fill(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8));
            if (borderCol != null) {
                g2.setColor(borderCol);
                g2.draw(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8));
            }
            g2.dispose();
            setForeground(isEnabled() ? fg : TEXT_SECONDARY);
            super.paintComponent(g);
        }
    }

    static class ModernTextField extends JTextField {
        private final String placeholder;
        ModernTextField(String placeholder) {
            this.placeholder = placeholder;
            setOpaque(false);
            setFont(new Font("SansSerif", Font.PLAIN, 12));
            setForeground(TEXT_PRIMARY);
            setBorder(new AbstractBorder() {
                @Override public Insets getBorderInsets(Component c) { return new Insets(7, 10, 7, 10); }
                @Override public void paintBorder(Component c, Graphics g, int x, int y, int w, int h) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setColor(c.hasFocus() ? ACCENT_PRIMARY : BORDER_INPUT);
                    g2.draw(new RoundRectangle2D.Double(x, y, w - 1, h - 1, 8, 8));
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
            g2.setColor(Color.WHITE);
            g2.fill(new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, 8, 8));
            super.paintComponent(g);
            if (getText().isEmpty() && !hasFocus()) {
                g2.setColor(TEXT_MUTED);
                g2.setFont(getFont());
                FontMetrics fm = g2.getFontMetrics();
                int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
                g2.drawString(placeholder, 10, y);
            }
            g2.dispose();
        }
    }

    static class ModernHeaderRenderer extends DefaultTableCellRenderer {
        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int r, int c) {
            JLabel lbl = (JLabel) super.getTableCellRendererComponent(t, v, s, f, r, c);
            lbl.setOpaque(true);
            lbl.setBackground(BG_TABLE_HEAD);
            lbl.setForeground(TEXT_SECONDARY);
            lbl.setFont(new Font("SansSerif", Font.BOLD, 11));
            lbl.setHorizontalAlignment((c == 4 || c == 5 || c == 6) ? SwingConstants.RIGHT : SwingConstants.LEFT);
            lbl.setBorder(new CompoundBorder(
                    new MatteBorder(0, 0, 1, 0, BORDER_SUBTLE),
                    new EmptyBorder(0, 12, 0, 12)
            ));
            return lbl;
        }
    }

    static class ModernCellRenderer extends DefaultTableCellRenderer {
        private final int align;
        private final boolean bold;
        ModernCellRenderer(int align, boolean bold) {
            this.align = align;
            this.bold = bold;
        }
        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean isSel, boolean f, int r, int c) {
            JLabel lbl = (JLabel) super.getTableCellRendererComponent(t, v, isSel, f, r, c);
            lbl.setHorizontalAlignment(align);
            lbl.setFont(new Font("SansSerif", bold ? Font.BOLD : Font.PLAIN, 12));
            lbl.setBorder(new EmptyBorder(0, 12, 0, 12));
            lbl.setBackground(isSel ? BG_ROW_SELECT : Color.WHITE);
            lbl.setForeground(TEXT_PRIMARY);
            return lbl;
        }
    }

    static class StatusPillRenderer extends JComponent implements TableCellRenderer {
        private SyncStatus status;
        private boolean isSelected;

        @Override public Component getTableCellRendererComponent(JTable t, Object val, boolean isSel, boolean f, int r, int c) {
            this.status = (val instanceof SyncStatus) ? (SyncStatus) val : SyncStatus.FAILED;
            this.isSelected = isSel;
            return this;
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(isSelected ? BG_ROW_SELECT : Color.WHITE);
            g2.fillRect(0, 0, getWidth(), getHeight());

            boolean ok = status == SyncStatus.VALIDATED;
            Color pillBg = ok ? PILL_GREEN_BG : PILL_AMBER_BG;
            Color pillFg = ok ? PILL_GREEN_FG : PILL_AMBER_FG;
            String label = ok ? "● Validated" : "● Queued";

            g2.setFont(new Font("SansSerif", Font.BOLD, 11));
            FontMetrics fm = g2.getFontMetrics();
            int pw = fm.stringWidth(label) + 18;
            int ph = 22;
            int px = 10;
            int py = (getHeight() - ph) / 2;

            g2.setColor(pillBg);
            g2.fill(new RoundRectangle2D.Double(px, py, pw, ph, 12, 12));
            g2.setColor(pillFg);
            g2.drawString(label, px + 9, py + (ph - fm.getHeight()) / 2 + fm.getAscent());
            g2.dispose();
        }
    }

    // --- FLOATING PAPER RECEIPT + QR MATRIX RENDERER ---
    static class ReceiptCanvas extends JPanel {
        private Invoice inv;

        ReceiptCanvas() {
            setBackground(new Color(241, 245, 249));
            setPreferredSize(new Dimension(290, 500));
        }

        void setInvoice(Invoice inv) {
            this.inv = inv;
            repaint();
        }

        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            int cardW = Math.min(280, getWidth() - 24);
            int x = (getWidth() - cardW) / 2;
            int y = 14;

            if (inv == null) {
                g2.setColor(TEXT_SECONDARY);
                g2.setFont(new Font("SansSerif", Font.PLAIN, 12));
                g2.drawString("Select an invoice to view receipt", 40, 80);
                g2.dispose();
                return;
            }

            // Paper sheet background
            g2.setColor(Color.WHITE);
            g2.fill(new RoundRectangle2D.Double(x, y, cardW, 465, 10, 10));
            g2.setColor(BORDER_SUBTLE);
            g2.draw(new RoundRectangle2D.Double(x, y, cardW, 465, 10, 10));

            g2.translate(x + 16, y + 18);
            paintReceipt(g2, inv, cardW - 32);
            g2.dispose();
        }

        static void paintReceipt(Graphics2D g2, Invoice inv, int w) {
            int y = 0;
            g2.setColor(TEXT_PRIMARY);
            g2.setFont(new Font("SansSerif", Font.BOLD, 14));
            g2.drawString("TAX INVOICE", 0, y + 14);

            g2.setFont(new Font("SansSerif", Font.BOLD, 10));
            boolean ok = inv.status == SyncStatus.VALIDATED;
            g2.setColor(ok ? PILL_GREEN_FG : PILL_AMBER_FG);
            g2.drawString(ok ? "MRA EIS VALIDATED" : "OFFLINE QUEUE", w - 105, y + 13);

            y += 28;
            g2.setColor(TEXT_SECONDARY);
            g2.setFont(new Font("SansSerif", Font.PLAIN, 11));
            g2.drawString("Invoice : " + inv.localId, 0, y); y += 16;
            g2.drawString("Issued  : " + inv.timestamp, 0, y); y += 16;
            g2.drawString("Buyer   : " + truncate(inv.customerName, 26), 0, y); y += 16;
            g2.drawString("TIN     : " + (inv.customerTin.isEmpty() ? "N/A (B2C)" : inv.customerTin), 0, y); y += 16;

            drawDashedLine(g2, 0, y, w); y += 18;

            g2.setColor(TEXT_PRIMARY);
            g2.setFont(new Font("SansSerif", Font.BOLD, 11));
            g2.drawString(truncate(inv.itemDescription, 30), 0, y); y += 16;

            g2.setColor(TEXT_SECONDARY);
            g2.setFont(new Font("SansSerif", Font.PLAIN, 11));
            g2.drawString(inv.quantity + " x MWK " + String.format("%,.2f", inv.unitPrice), 0, y);
            drawRight(g2, String.format("MWK %,.2f", inv.subtotal), w, y); y += 18;

            drawDashedLine(g2, 0, y, w); y += 18;

            g2.drawString("Subtotal", 0, y);
            drawRight(g2, String.format("MWK %,.2f", inv.subtotal), w, y); y += 18;

            g2.drawString(inv.taxCategory.label, 0, y);
            drawRight(g2, String.format("MWK %,.2f", inv.vatAmount), w, y); y += 22;

            g2.setColor(TEXT_PRIMARY);
            g2.setFont(new Font("SansSerif", Font.BOLD, 14));
            g2.drawString("TOTAL", 0, y);
            drawRight(g2, String.format("MWK %,.2f", inv.total), w, y); y += 20;

            drawDashedLine(g2, 0, y, w); y += 18;

            // Render deterministic visual QR code matrix
            int qrSize = 105;
            int qrX = (w - qrSize) / 2;
            drawQrCode(g2, inv.qrPayload, qrX, y, qrSize);
            y += qrSize + 18;

            g2.setColor(TEXT_SECONDARY);
            g2.setFont(new Font("Monospaced", Font.BOLD, 11));
            FontMetrics fm = g2.getFontMetrics();
            int refX = Math.max(0, (w - fm.stringWidth(inv.fiscalRef)) / 2);
            g2.drawString(inv.fiscalRef, refX, y);
        }

        private static void drawRight(Graphics2D g2, String text, int width, int y) {
            int tw = g2.getFontMetrics().stringWidth(text);
            g2.drawString(text, width - tw, y);
        }

        private static void drawDashedLine(Graphics2D g2, int x, int y, int w) {
            Stroke old = g2.getStroke();
            g2.setColor(BORDER_SUBTLE);
            g2.setStroke(new BasicStroke(1, BasicStroke.CAP_BUTT, BasicStroke.JOIN_BEVEL, 0, new float[]{4}, 0));
            g2.drawLine(x, y, x + w, y);
            g2.setStroke(old);
        }

        private static void drawQrCode(Graphics2D g2, String payload, int ox, int oy, int size) {
            int grid = 21;
            int cell = size / grid;
            long seed = payload.hashCode() * 31L + payload.length();

            g2.setColor(Color.WHITE);
            g2.fillRect(ox - 4, oy - 4, grid * cell + 8, grid * cell + 8);
            g2.setColor(TEXT_PRIMARY);

            for (int r = 0; r < grid; r++) {
                for (int c = 0; c < grid; c++) {
                    if (isFinder(r, c, grid)) {
                        if (isFinderDark(r, c, grid)) g2.fillRect(ox + c * cell, oy + r * cell, cell, cell);
                    } else {
                        seed = (seed * 6364136223846793005L + 1442695040888963407L);
                        if (((seed >>> 32) & 1) == 1) {
                            g2.fillRect(ox + c * cell, oy + r * cell, cell, cell);
                        }
                    }
                }
            }
        }

        private static boolean isFinder(int r, int c, int g) {
            return (r < 7 && c < 7) || (r < 7 && c >= g - 7) || (r >= g - 7 && c < 7);
        }

        private static boolean isFinderDark(int r, int c, int g) {
            int lr = r >= g - 7 ? r - (g - 7) : r;
            int lc = c >= g - 7 ? c - (g - 7) : c;
            return lr == 0 || lr == 6 || lc == 0 || lc == 6 || (lr >= 2 && lr <= 4 && lc >= 2 && lc <= 4);
        }

        private static String truncate(String s, int max) {
            return s.length() <= max ? s : s.substring(0, max - 2) + "..";
        }
    }

    // --- CRISP VECTOR ICONS (NO BROKEN EMOJIS) ---
    static class VectorIcon implements Icon {
        enum Type { SHIELD, SYNC, PRINT, COPY, UPLOAD, DOWNLOAD, FILE }
        private final Type type;
        private final Color color;
        private final int size;

        VectorIcon(Type type, Color color, int size) {
            this.type = type; this.color = color; this.size = size;
        }
        @Override public int getIconWidth() { return size; }
        @Override public int getIconHeight() { return size; }

        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(color);
            g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            int s = size;

            switch (type) {
                case SHIELD:
                    g2.fillRoundRect(x + 2, y + 2, s - 4, s - 4, 5, 5);
                    g2.setColor(Color.WHITE);
                    g2.drawLine(x + 5, y + s / 2, x + s / 2 - 1, y + s - 5);
                    g2.drawLine(x + s / 2 - 1, y + s - 5, x + s - 5, y + 5);
                    break;
                case PRINT:
                    g2.drawRect(x + 3, y + 1, s - 6, 4);
                    g2.drawRoundRect(x + 1, y + 5, s - 2, s - 8, 2, 2);
                    g2.setColor(BG_CARD);
                    g2.fillRect(x + 3, y + s - 5, s - 6, 5);
                    g2.setColor(color);
                    g2.drawRect(x + 3, y + s - 5, s - 6, 4);
                    break;
                case COPY:
                    g2.drawRect(x + 4, y + 4, s - 6, s - 6);
                    g2.drawLine(x + 2, y + 2, x + s - 4, y + 2);
                    g2.drawLine(x + 2, y + 2, x + 2, y + s - 4);
                    break;
                case UPLOAD:
                    g2.drawLine(x + s / 2, y + 2, x + s / 2, y + s - 4);
                    g2.drawLine(x + 3, y + 6, x + s / 2, y + 2);
                    g2.drawLine(x + s - 3, y + 6, x + s / 2, y + 2);
                    g2.drawLine(x + 2, y + s - 2, x + s - 2, y + s - 2);
                    break;
                case DOWNLOAD:
                    g2.drawLine(x + s / 2, y + 2, x + s / 2, y + s - 4);
                    g2.drawLine(x + 3, y + s - 7, x + s / 2, y + s - 4);
                    g2.drawLine(x + s - 3, y + s - 7, x + s / 2, y + s - 4);
                    g2.drawLine(x + 2, y + s - 1, x + s - 2, y + s - 1);
                    break;
                case SYNC:
                    g2.drawArc(x + 2, y + 2, s - 4, s - 4, 30, 290);
                    break;
                case FILE:
                    g2.drawRect(x + 3, y + 1, s - 6, s - 2);
                    g2.drawLine(x + 5, y + 5, x + s - 5, y + 5);
                    g2.drawLine(x + 5, y + 8, x + s - 5, y + 8);
                    break;
            }
            g2.dispose();
        }
    }
}