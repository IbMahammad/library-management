package az.library.management.config;

import az.library.management.exceptions.CommitFailedException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.transaction.autoconfigure.TransactionManagerCustomizers;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

/**
 * Replaces Boot's JPA transaction manager with one that wraps every COMMIT failure in {@link CommitFailedException}.
 * Why: if the connection drops during COMMIT the outcome is unknown, but Spring would report it like an ordinary
 * connection error (503, "retry"), and a retried borrow could then create a second loan. The handler maps it to 500.
 */
@Configuration(proxyBeanMethods = false)
public class TransactionConfig {

    @Bean
    public JpaTransactionManager transactionManager(ObjectProvider<TransactionManagerCustomizers> customizers) {
        JpaTransactionManager transactionManager = new JpaTransactionManager() {
            @Override
            protected void doCommit(DefaultTransactionStatus status) {
                try {
                    super.doCommit(status);
                } catch (RuntimeException e) {
                    throw new CommitFailedException(e);
                }
            }
        };
        customizers.ifAvailable(c -> c.customize(transactionManager));
        return transactionManager;
    }
}
