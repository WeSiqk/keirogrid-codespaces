package com.keirogrid;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class ArchitectureTest {
    @Test
    void applicationCannotSpawnShellsOrLoadOperatorNativeLibraries() {
        var classes = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.keirogrid");
        noClasses().should().dependOnClassesThat().haveFullyQualifiedName("java.lang.ProcessBuilder").check(classes);
        noClasses().should().dependOnClassesThat().haveFullyQualifiedName("java.lang.Runtime").check(classes);
        noClasses().should().callMethod(System.class, "load", String.class).check(classes);
        noClasses().should().callMethod(System.class, "loadLibrary", String.class).check(classes);
        noClasses().should().dependOnClassesThat().resideInAnyPackage("com.sun.jna..", "java.lang.foreign..", "java.awt..", "javax.imageio..", "javax.sound..").check(classes);
    }

    @Test
    void controllersCannotReachPersistenceDirectly() {
        var classes = new ClassFileImporter().importPackages("com.keirogrid");
        noClasses().that().haveSimpleNameEndingWith("Controller")
                .should().dependOnClassesThat().resideInAnyPackage("..repository..", "..persistence..", "jakarta.persistence..")
                .check(classes);
    }
}
