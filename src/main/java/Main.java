import java.util.Scanner;

public class Main {
    public static void main(String[] args) throws Exception {
        Scanner scanner = new Scanner(System.in);

        while (true) {
            System.out.print("$ ");

            String input = scanner.nextLine();

            if (input.equals("exit")) {
                break; // exits the loop and ends the program
            }

            String command = input.split(" ")[0];
            System.out.println(command + ": command not found");
        }
    }
}
