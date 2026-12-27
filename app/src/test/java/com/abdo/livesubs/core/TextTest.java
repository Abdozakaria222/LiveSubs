package com.abdo.livesubs.core;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.List;

public class TextTest {

    private static void tidy(String in, String out) { assertEquals(out, TextTidy.clean(in)); }

    @Test public void cleansSpokenEnglish() {
        tidy(" I'm gonna go, you wanna come?", "I'm going to go, you want to come?");
        tidy("I gotta go.", "I have to go.");
        tidy("I've gotta go.", "I've got to go.");
        tidy("Uh, I I think the the man, um, left.", "I think the man, left.");
        tidy("I, I think so.", "I think so.");
        tidy("No, no, no, no! Stop it.", "No, no, no, no! Stop it.".replace("No, no, no, no!", "No, no!"));
        tidy("What are you doin' here?", "What are you doing here?");
        tidy("THIS IS THE LAST TIME I ASK YOU", "This is the last time I ask you");
        tidy("I want to I want to tell you something.", "I want to tell you something.");
        tidy("Well, you know, I never liked him much.", "I never liked him much.");
        tidy("It's very very good.", "It's very very good.");
        tidy("C’mon, let’s go", "Come on, let's go");
        tidy("", "");
        tidy(" . ", "");
        tidy("The song ended.", "The song ended.");
        tidy("Give 'em hell.", "Give them hell.");
        tidy("He is so-called king.", "He is so-called king.");
    }

    @Test public void tableLoads() {
        Idioms t = Idioms.english();
        assertTrue("" + t.lineCount(), t.lineCount() > 600);
        assertTrue("" + t.ruleCount(), t.ruleCount() > 500);
    }

    @Test public void wholeLines() {
        Idioms t = Idioms.english();
        assertEquals("ماذا تفعل هنا؟", t.line("What are you doing here?"));
        assertEquals("يا إلهي!", t.line("Oh my God!"));
        assertEquals("حقًا؟", t.line("Really?"));
        assertNull(t.line("Really good question"));
        assertEquals("حسنًا. هيا بنا!", t.lines("Okay. Let's go."));
        assertNull(t.lines("Okay. The train leaves at nine."));
        assertEquals("حظًا موفقًا!", t.line("Break a leg!"));
        // a question never borrows the text of a statement
        assertNull(t.line("Goodbye?"));
    }

    private static void plain(String in, String out) { assertEquals(out, Idioms.english().plain(in)); }

    @Test public void idiomsBecomePlainEnglish() {
        plain("He kicked the bucket last year.", "He died last year.");
        plain("The exam was a piece of cake.", "The exam was very easy.");
        plain("It cost me an arm and a leg.", "It cost me a lot of money.");
        plain("Are you pulling my leg?", "Are you joking with me?");
        plain("Quit pulling his leg.", "Quit joking with him.");
        plain("She's out of your league.", "She's too good for you.");
        plain("I've got your back.", "I will protect you.");
        plain("You hit the nail on the head.", "You were exactly right.");
        plain("She stood me up again last night.", "She failed to meet me again last night.");
        plain("The deal is off. Tell your boss.", "The deal is cancelled. Tell your boss.");
        plain("You freaked me out.", "You scared me.");
        plain("I don't give a damn about money.", "I don't care about money.");
        plain("I'm tired as hell.", "I'm extremely tired.");
        plain("I sure as hell won't.", "I certainly won't.");
        plain("He owes me five grand.", "He owes me five thousand dollars.");
        plain("The cops are here.", "The police are here.");
        plain("A cop shot him.", "A police officer shot him.");
        plain("They passed out from the heat.", "They fainted from the heat.");
        plain("Don't mess with me.", "Don't provoke me.");
        plain("You screwed up my life.", "You ruined your life.".replace("your", "my"));
        plain("I think we should hit the road.", "I think we should leave.");
        plain("He left for good.", "He left forever.");
        plain("He left for good reason.", "He left for good reason.");
        plain("I don't buy it.", "I don't believe it.");
        plain("They stabbed Michael in the back.", "They betrayed Michael.");
        plain("We need to get even.", "We need to take revenge.");
        plain("This is bullshit.", "This is nonsense.");
        plain("It's up in the air.", "It's undecided.");
    }

    @Test public void ordinaryWordsAreLeftAlone() {
        for (String s : new String[]{
                "He was hit on the head.", "Passed out the papers to the class.", "Put the bucket down.",
                "I have my back against the wall.", "The good news came for us.", "Set the table up there.",
                "The cake was delicious.", "She broke her leg.", "Hang out the washing.", "We ran out of milk.",
                "The boat is leaving.", "It's raining.", "Years were wasted." }) {
            assertEquals(s, Idioms.english().plain(s));
        }
    }

    @Test public void arabicPolish() {
        assertEquals("ماذا تفعل؟", ArabicText.polish(" ماذا تفعل ؟ "));
        assertEquals("نعم، أعرف ذلك", ArabicText.polish("نعم , أعرف ذلك."));
        assertEquals("دفعت 1,000 دولار", ArabicText.polish("دفعت 1,000 دولار."));
        assertEquals("انتظر…", ArabicText.polish("انتظر..."));
        assertEquals("لا! توقف", ArabicText.polish("لا!توقف."));
        assertEquals("الساعة 3.5", ArabicText.polish("الساعة 3.5"));
        assertEquals("", ArabicText.polish(null));
    }

    @Test public void linesAreBalanced() {
        String s = "أخبرتك ألف مرة ألا تفتح هذا الباب، لكنك لا تستمع إليّ أبدًا";
        List<List<String>> p = ArabicText.pages(s, 40);
        assertEquals(1, p.size());
        assertEquals(2, p.get(0).size());
        assertTrue(p.get(0).get(0).endsWith("،"));
        assertEquals(s, String.join(" ", p.get(0)));

        assertEquals(1, ArabicText.pages("هيا بنا!", 40).get(0).size());

        String longText = "عندما وصلنا إلى المدينة في ذلك المساء كان المطر ينهمر بغزارة، ولم يكن هناك أحد في الشوارع، "
                + "فقررنا أن نبحث عن فندق صغير نقضي فيه الليلة قبل أن نكمل رحلتنا إلى الشمال في الصباح الباكر";
        List<List<String>> pages = ArabicText.pages(longText, 40);
        assertTrue(pages.size() >= 2);
        StringBuilder all = new StringBuilder();
        for (List<String> page : pages) {
            assertTrue(page.size() <= 2);
            for (String l : page) {
                assertTrue(l + " " + ArabicText.width(l), ArabicText.width(l) <= 40);
                all.append(l).append(' ');
            }
        }
        assertEquals(longText, all.toString().trim());
        assertEquals(2, ArabicText.tail(longText, 40).size());
        assertTrue(longText.endsWith(ArabicText.tail(longText, 40).get(1)));
    }

    @Test public void sentencesAreSplitAndJoined() {
        assertEquals(java.util.Arrays.asList("We ran out of time.", "The bomb is going to explode."),
                Sentences.split(" We ran out of time. The bomb is going to explode. "));
        assertEquals(java.util.Arrays.asList("Dr. Miller called J. Smith.", "So did I.", "\"Really?\"", "Yes!"),
                Sentences.split("Dr. Miller called J. Smith. So did I. \"Really?\" Yes!"));
        assertEquals(java.util.Collections.singletonList("It costs 3.50 dollars"), Sentences.split("It costs 3.50 dollars"));
        assertEquals("نفد الوقت. ستنفجر القنبلة", Sentences.join(Sentences.split("Time is up. The bomb will explode."),
                java.util.Arrays.asList("نفد الوقت", "ستنفجر القنبلة")));
        assertEquals("حقًا؟ نعم! هيا", Sentences.join(Sentences.split("Really? Yes! Come on."),
                java.util.Arrays.asList("حقًا", "نعم", "هيا")));
        assertEquals("هل أنت مجنون؟ سوف يقتلونك.", Sentences.join(Sentences.split("Are you crazy? They will kill you."),
                java.util.Arrays.asList("هل أنت مجنون؟", "سوف يقتلونك.")));
    }

    @Test public void openEndsAreCutOff() {
        assertEquals("We need to get out of here", TextTidy.settled("We need to get out of here before the"));
        assertEquals("The doctor said she will be fine", TextTidy.settled("The doctor said she will be fine, but she"));
        assertEquals("I love her", TextTidy.settled("I love her"));
        assertEquals("", TextTidy.settled("And if I"));
        assertEquals("", TextTidy.settled("Why don't you just"));
        assertEquals("Why don't you just admit", TextTidy.settled("Why don't you just admit that you"));
        assertEquals("I love you", TextTidy.settled("I love you"));
        assertEquals("Robot's memory synced", TextTidy.dropLoose("Robot's memory synced and"));
        assertEquals("What is it good for?", TextTidy.dropLoose("What is it good for?"));
        assertEquals("I want to.", TextTidy.dropLoose("I want to."));
        assertEquals("And", TextTidy.dropLoose("And"));
        assertEquals("تمت مزامنة الذاكرة", ArabicText.polish("تمت مزامنة الذاكرة و"));
        assertEquals("", TextTidy.settled(""));
    }

    @Test public void callsBeforeTheSentence() {
        Idioms t = Idioms.english();
        assertArrayEquals(new String[]{"حسنًا", ""}, t.lead("All right, fine."));
        assertArrayEquals(new String[]{"لا", "I don't know."}, t.lead("No, I don't know."));
        assertArrayEquals(new String[]{"هيا", "it's not that bad."}, t.lead("Come on, it's not that bad."));
        assertArrayEquals(new String[]{"", "Fire, water and earth."}, t.lead("Fire, water and earth."));
        assertArrayEquals(new String[]{"", "Paris is far."}, t.lead("Paris is far."));
        assertArrayEquals(new String[]{"نعم، سيدي", "right away."}, t.lead("Yes, sir, right away."));
    }
}
