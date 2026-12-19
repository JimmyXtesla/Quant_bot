import javax.swing.*;
import javax.swing.border.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;

public class Main {
    private static JTable table;
    private static JTextField nameBox;
    private static JTextField formulaField;

    // Track font settings from the Ribbon
    private static String currentFont = "Calibri";
    private static int currentSize = 12;
    private static boolean isBold = false;
    private static boolean isItalic = false;

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            // Use the OS native look (Windows/Mac) for a cleaner, modern look
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {}

            JFrame frame = new JFrame("Book1 - Excel");
            frame.setSize(980, 600);
            frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            frame.setLocationRelativeTo(null);
            frame.setLayout(new BorderLayout());

            // 1. Create the Spreadsheet Grid first so the Ribbon can control it
            String[] columns = {"A", "B", "C", "D", "E", "F", "G", "H", "I", "J"};
            DefaultTableModel model = new DefaultTableModel(columns, 25);
            table = new JTable(model);
            table.setCellSelectionEnabled(true); // Select single cells like Excel
            table.setRowHeight(22);
            table.setGridColor(new Color(217, 217, 217));
            table.setShowGrid(true);
            updateTableFont();

            // 2. Build the Top Bar (Quick Access + Ribbon + Formula Bar)
            JPanel topContainer = new JPanel(new BorderLayout());
            topContainer.add(createQuickAccessBar(), BorderLayout.NORTH);
            topContainer.add(createRibbon(), BorderLayout.CENTER);
            topContainer.add(createFormulaBar(), BorderLayout.SOUTH);

            // 3. Assemble Frame
            frame.add(topContainer, BorderLayout.NORTH);
            frame.add(new JScrollPane(table), BorderLayout.CENTER);

            // 4. Connect Table Selection <-> Formula Bar
            setupInteractions();

            frame.setVisible(true);
        });
    }

    // --- 1. GREEN EXCEL HEADER / QUICK ACCESS TOOLBAR ---
    private static JPanel createQuickAccessBar() {
        JPanel bar = new JPanel(new BorderLayout());
        bar.setBackground(new Color(33, 115, 70)); // Signature Excel Green
        bar.setBorder(new EmptyBorder(4, 8, 4, 8));

        JPanel leftButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        leftButtons.setOpaque(false);

        String[] quickActions = {"Save", "Undo", "Redo"};
        for (String text : quickActions) {
            JButton btn = new JButton(text);
            btn.setFocusPainted(false);
            btn.setForeground(Color.WHITE);
            btn.setBackground(new Color(25, 92, 55));
            btn.setBorder(new EmptyBorder(3, 8, 3, 8));
            leftButtons.add(btn);
        }

        JLabel title = new JLabel("Book1 - Excel", SwingConstants.CENTER);
        title.setForeground(Color.WHITE);
        title.setFont(new Font("SansSerif", Font.BOLD, 12));

        JLabel userLabel = new JLabel("Sign in", SwingConstants.RIGHT);
        userLabel.setForeground(new Color(220, 240, 225));

        bar.add(leftButtons, BorderLayout.WEST);
        bar.add(title, BorderLayout.CENTER);
        bar.add(userLabel, BorderLayout.EAST);
        return bar;
    }

    // --- 2. THE RIBBON (TABBED TOOLBAR) ---
    private static JTabbedPane createRibbon() {
        JTabbedPane ribbon = new JTabbedPane();
        ribbon.setBackground(new Color(243, 243, 243));

        // Add the main "Home" tab
        ribbon.addTab("Home", createHomeTab());

        // Add placeholder tabs just like Excel
        ribbon.addTab("Insert", createPlaceholderTab("Insert Tables, Charts, and Pictures here"));
        ribbon.addTab("Page Layout", createPlaceholderTab("Margins, Orientation, and Themes here"));
        ribbon.addTab("Formulas", createPlaceholderTab("Function Library and Calculation options here"));
        ribbon.addTab("Data", createPlaceholderTab("Sort, Filter, and Data Tools here"));
        ribbon.addTab("View", createPlaceholderTab("Zoom, Freeze Panes, and Gridlines here"));

        return ribbon;
    }

    private static JPanel createHomeTab() {
        JPanel homePanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 4));
        homePanel.setBackground(new Color(243, 243, 243));
        homePanel.setBorder(new MatteBorder(0, 0, 1, 0, new Color(210, 210, 210)));

        // GROUP 1: Clipboard
        JPanel clipboardControls = new JPanel(new BorderLayout(4, 2));
        clipboardControls.setOpaque(false);
        JButton pasteBtn = createToolButton("Paste");
        pasteBtn.setPreferredSize(new Dimension(52, 46));
        JPanel cutCopyPanel = new JPanel(new GridLayout(2, 1, 2, 2));
        cutCopyPanel.setOpaque(false);
        cutCopyPanel.add(createToolButton("Cut"));
        cutCopyPanel.add(createToolButton("Copy"));
        clipboardControls.add(pasteBtn, BorderLayout.WEST);
        clipboardControls.add(cutCopyPanel, BorderLayout.CENTER);
        homePanel.add(createRibbonGroup("Clipboard", clipboardControls));

        // GROUP 2: Font
        JPanel fontControls = new JPanel(new GridLayout(2, 1, 2, 4));
        fontControls.setOpaque(false);

        JPanel fontTopRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 0));
        fontTopRow.setOpaque(false);
        JComboBox<String> fontBox = new JComboBox<>(new String[]{"Calibri", "Arial", "Times New Roman", "Consolas"});
        JComboBox<Integer> sizeBox = new JComboBox<>(new Integer[]{10, 11, 12, 14, 16, 18, 22});
        sizeBox.setSelectedItem(12);
        fontBox.addActionListener(e -> {
            currentFont = (String) fontBox.getSelectedItem();
            updateTableFont();
        });
        sizeBox.addActionListener(e -> {
            currentSize = (Integer) sizeBox.getSelectedItem();
            updateTableFont();
        });
        fontTopRow.add(fontBox);
        fontTopRow.add(sizeBox);

        JPanel fontBottomRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 0));
        fontBottomRow.setOpaque(false);
        JToggleButton boldBtn = new JToggleButton("<html><b>B</b></html>");
        JToggleButton italicBtn = new JToggleButton("<html><i>I</i></html>");
        JToggleButton underlineBtn = new JToggleButton("<html><u>U</u></html>");
        boldBtn.setFocusPainted(false);
        italicBtn.setFocusPainted(false);
        underlineBtn.setFocusPainted(false);
        boldBtn.addActionListener(e -> { isBold = boldBtn.isSelected(); updateTableFont(); });
        italicBtn.addActionListener(e -> { isItalic = italicBtn.isSelected(); updateTableFont(); });

        fontBottomRow.add(boldBtn);
        fontBottomRow.add(italicBtn);
        fontBottomRow.add(underlineBtn);
        fontBottomRow.add(createToolButton("Fill"));
        fontBottomRow.add(createToolButton("Color"));

        fontControls.add(fontTopRow);
        fontControls.add(fontBottomRow);
        homePanel.add(createRibbonGroup("Font", fontControls));

        // GROUP 3: Alignment
        JPanel alignControls = new JPanel(new GridLayout(2, 1, 2, 4));
        alignControls.setOpaque(false);

        JPanel alignTopRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        alignTopRow.setOpaque(false);
        ButtonGroup alignGroup = new ButtonGroup();
        for (String align : new String[]{"Left", "Center", "Right"}) {
            JToggleButton btn = new JToggleButton(align);
            btn.setFocusPainted(false);
            alignGroup.add(btn);
            alignTopRow.add(btn);
        }

        JPanel alignBottomRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        alignBottomRow.setOpaque(false);
        alignBottomRow.add(createToolButton("Wrap Text"));
        alignBottomRow.add(createToolButton("Merge & Center"));

        alignControls.add(alignTopRow);
        alignControls.add(alignBottomRow);
        homePanel.add(createRibbonGroup("Alignment", alignControls));

        // GROUP 4: Number
        JPanel numberControls = new JPanel(new GridLayout(2, 1, 2, 4));
        numberControls.setOpaque(false);
        JComboBox<String> formatBox = new JComboBox<>(new String[]{"General", "Number", "Currency", "Percentage", "Date"});
        JPanel numBtns = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
        numBtns.setOpaque(false);
        numBtns.add(createToolButton("$"));
        numBtns.add(createToolButton("%"));
        numBtns.add(createToolButton(","));
        numBtns.add(createToolButton(".00"));
        numberControls.add(formatBox);
        numberControls.add(numBtns);
        homePanel.add(createRibbonGroup("Number", numberControls));

        // GROUP 5: Editing
        JPanel editControls = new JPanel(new GridLayout(2, 2, 3, 3));
        editControls.setOpaque(false);
        editControls.add(createToolButton("Σ AutoSum"));
        editControls.add(createToolButton("Clear"));
        editControls.add(createToolButton("Sort & Filter"));
        editControls.add(createToolButton("Find"));
        homePanel.add(createRibbonGroup("Editing", editControls));

        return homePanel;
    }

    // Helper: Wraps controls in a Ribbon Group with a subtle right border & bottom label
    private static JPanel createRibbonGroup(String groupName, JComponent content) {
        JPanel group = new JPanel(new BorderLayout(0, 4));
        group.setOpaque(false);
        group.setBorder(new CompoundBorder(
                new MatteBorder(0, 0, 0, 1, new Color(210, 210, 210)), // Vertical divider
                new EmptyBorder(2, 6, 2, 8)
        ));

        JLabel titleLabel = new JLabel(groupName, SwingConstants.CENTER);
        titleLabel.setFont(new Font("SansSerif", Font.PLAIN, 10));
        titleLabel.setForeground(new Color(110, 110, 110));

        group.add(content, BorderLayout.CENTER);
        group.add(titleLabel, BorderLayout.SOUTH);
        return group;
    }

    private static JButton createToolButton(String text) {
        JButton btn = new JButton(text);
        btn.setFocusPainted(false);
        btn.setMargin(new Insets(2, 6, 2, 6));
        return btn;
    }

    private static JPanel createPlaceholderTab(String message) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 15, 25));
        panel.setBackground(new Color(243, 243, 243));
        panel.add(new JLabel(message));
        return panel;
    }

    // --- 3. THE FORMULA BAR ---
    private static JPanel createFormulaBar() {
        JPanel formulaBar = new JPanel(new BorderLayout(6, 0));
        formulaBar.setBackground(Color.WHITE);
        formulaBar.setBorder(new CompoundBorder(
                new MatteBorder(0, 0, 1, 0, new Color(200, 200, 200)),
                new EmptyBorder(4, 6, 4, 6)
        ));

        // Left side: Name Box (e.g., A1) + fx icon
        JPanel leftSide = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        leftSide.setOpaque(false);

        nameBox = new JTextField("A1", 5);
        nameBox.setHorizontalAlignment(SwingConstants.CENTER);
        nameBox.setEditable(false);
        nameBox.setBackground(Color.WHITE);

        JLabel fxLabel = new JLabel(" fx ");
        fxLabel.setFont(new Font("Serif", Font.ITALIC | Font.BOLD, 14));
        fxLabel.setForeground(new Color(90, 90, 90));

        leftSide.add(nameBox);
        leftSide.add(fxLabel);

        // Center: Wide formula/value input field
        formulaField = new JTextField();

        formulaBar.add(leftSide, BorderLayout.WEST);
        formulaBar.add(formulaField, BorderLayout.CENTER);
        return formulaBar;
    }

    // --- 4. INTERACTIVITY ---
    private static void setupInteractions() {
        // Update Name Box & Formula Bar when clicking or arrowing to a cell
        Runnable syncFromTable = () -> {
            int row = table.getSelectedRow();
            int col = table.getSelectedColumn();
            if (row >= 0 && col >= 0) {
                String cellRef = (char) ('A' + col) + "" + (row + 1);
                nameBox.setText(cellRef);
                Object val = table.getValueAt(row, col);
                formulaField.setText(val != null ? val.toString() : "");
            }
        };

        table.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) syncFromTable.run();
        });
        table.getColumnModel().getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) syncFromTable.run();
        });

        // Pressing Enter in the Formula Bar writes the text into the selected cell
        formulaField.addActionListener(e -> {
            int row = table.getSelectedRow();
            int col = table.getSelectedColumn();
            if (row >= 0 && col >= 0) {
                table.setValueAt(formulaField.getText(), row, col);
            }
        });
    }

    private static void updateTableFont() {
        int style = (isBold ? Font.BOLD : Font.PLAIN) | (isItalic ? Font.ITALIC : Font.PLAIN);
        table.setFont(new Font(currentFont, style, currentSize));
    }
}