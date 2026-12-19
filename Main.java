import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.util.Scanner;

public class Main {
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            JFrame frame = new JFrame("My Swing App");
            JButton button = new JButton("Click Me");

            frame.add(button);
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