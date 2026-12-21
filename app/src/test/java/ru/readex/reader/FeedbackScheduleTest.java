package ru.readex.reader;

import java.time.LocalDate;
import org.junit.Test;
import static org.junit.Assert.*;

public class FeedbackScheduleTest {
    private final LocalDate first=LocalDate.of(2026,1,24);
    @Test public void waitForAWeekAndThreeDifferentActiveDays(){
        assertFalse(FeedbackSchedule.due(first.plusDays(6),first.toEpochDay(),0,0,127));
        assertFalse(FeedbackSchedule.due(first.plusDays(7),first.toEpochDay(),0,0,3));
        assertFalse(FeedbackSchedule.due(first.plusDays(7),first.toEpochDay(),0,0,14));
        assertTrue(FeedbackSchedule.due(first.plusDays(7),first.toEpochDay(),0,0,69));
    }
    @Test public void rollingDaysExpireAndNeverDuplicate(){
        assertEquals(5,FeedbackSchedule.recentDays(5,0));
        assertEquals(10,FeedbackSchedule.recentDays(69,1));
        assertEquals(0,FeedbackSchedule.recentDays(7,7));
        assertEquals(0,FeedbackSchedule.recentDays(7,-1));
    }
    @Test public void calendarMonthsAndTwoPromptsMaximum(){
        long last=first.plusDays(7).toEpochDay();
        LocalDate next=LocalDate.of(2026,4,30);
        assertFalse(FeedbackSchedule.due(next.minusDays(1),first.toEpochDay(),last,1,7));
        assertFalse(FeedbackSchedule.due(next.minusDays(1),first.toEpochDay(),last,0,7));
        assertTrue(FeedbackSchedule.due(next,first.toEpochDay(),last,1,7));
        assertFalse(FeedbackSchedule.due(next.plusYears(1),first.toEpochDay(),last,2,127));
    }
}
