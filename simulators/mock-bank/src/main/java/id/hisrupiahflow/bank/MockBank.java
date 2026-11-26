package id.hisrupiahflow.bank;

import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.*;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class MockBank {
  public static void main(String[] args) {
    SpringApplication.run(MockBank.class, args);
  }
}
