import javax.swing.JButton;
import javax.swing.JFrame;


public class Main {
    public static void main(String[] args) {
        JFrame frame = new JFrame("My Swing App");
        JButton button = new JButton("Click Me");
        // Add the button to the frame
        frame.add(button);
        frame.setSize(300, 200);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setVisible(true);
        button.addActionListener(e -> {
            System.out.println("Button clicked!");
        });
        String name = "John Doe";
        System.out.println("Name: " + name);
    }
}
