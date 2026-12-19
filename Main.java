import java.awt.BorderLayout; // <-- Needed for BorderLayout.CENTER / SOUTH
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import java.util.Scanner;

public class Main {
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            JFrame frame = new JFrame("My Swing App");

            // 1. Create components (SwingConstants.CENTER centers the text inside the label)
            JLabel label1 = new JLabel("Hello fellas", SwingConstants.CENTER);
            JButton button = new JButton("Click Me");

            // 2. Add them to specific regions of the JFrame using BorderLayout
            frame.add(label1, BorderLayout.CENTER);
            frame.add(button, BorderLayout.SOUTH);

            frame.setSize(300, 200);
            frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            frame.setVisible(true);

            button.addActionListener(e -> System.out.println("Button clicked!"));
        });

        String name = "John Doe";
        System.out.println("Name: " + name);

        try (Scanner scanner = new Scanner(System.in)) {
            System.out.print("Enter your age: ");
            if (scanner.hasNextInt()) {
                int age = scanner.nextInt();
                System.out.println("Age: " + age);
            } else {
                System.out.println("Please enter a valid number.");
            }
        }
    }
}