package com.kernel.ai.core.skills.natives

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2645 on device: the leading-article pattern that list adds run over every item before storing it, compiled and
 * run on the Android regex engine (ICU). Android's engine rejects some constructs the desktop JVM accepts and gives
 * \s, \b and friends Unicode meanings (#1968), so JVM unit tests alone cannot prove this pattern is device-safe.
 */
@RunWith(AndroidJUnit4::class)
class ListLeadingArticleStripDeviceTest {

    @Test
    fun stripsSpokenArticles() {
        assertEquals("bottle brush", stripLeadingArticle("a bottle brush"))
        assertEquals("apple", stripLeadingArticle("an apple"))
        assertEquals("milk", stripLeadingArticle("some milk"))
        assertEquals("Bottle brush", stripLeadingArticle("A Bottle brush"))
        assertEquals("bottle brush", stripLeadingArticle("a  bottle brush"))
    }

    @Test
    fun keepsQuantitiesAndNonArticles() {
        assertEquals("a dozen eggs", stripLeadingArticle("a dozen eggs"))
        assertEquals("a few apples", stripLeadingArticle("a few apples"))
        assertEquals("a couple of weeks", stripLeadingArticle("a couple of weeks"))
        assertEquals("a lot of milk", stripLeadingArticle("a lot of milk"))
        assertEquals("a bit of sugar", stripLeadingArticle("a bit of sugar"))
        assertEquals("a little milk", stripLeadingArticle("a little milk"))
        assertEquals("a half cup of sugar", stripLeadingArticle("a half cup of sugar"))
        assertEquals("a pair of shoes", stripLeadingArticle("a pair of shoes"))
        assertEquals("a hundred grams of flour", stripLeadingArticle("a hundred grams of flour"))
        assertEquals("a thousand miles", stripLeadingArticle("a thousand miles"))
        assertEquals("a quarter pound of mince", stripLeadingArticle("a quarter pound of mince"))
        assertEquals("a third cup of sugar", stripLeadingArticle("a third cup of sugar"))
        assertEquals("the milk", stripLeadingArticle("the milk"))
        assertEquals("A2 milk", stripLeadingArticle("A2 milk"))
        assertEquals("something", stripLeadingArticle("something"))
        assertEquals("anything", stripLeadingArticle("anything"))
        assertEquals("a", stripLeadingArticle("a"))
        assertEquals("some", stripLeadingArticle("some"))
    }
}
