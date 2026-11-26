package id.hisrupiahflow;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
class BoundariesTest {
 @Test void businessRulesDoNotCallTransportOrReadAdminModels(){
   var product=new ClassFileImporter().importPackages("id.hisrupiahflow");
   noClasses().that().resideInAPackage("..payments..").should().dependOnClassesThat()
     .resideInAnyPackage("..bankrail..","..operations..","..reconciliation..").check(product);
   noClasses().that().resideInAPackage("..rail").should().dependOnClassesThat()
     .resideInAnyPackage("org.springframework..","..payments..","..operations..").check(product);
 }
}
